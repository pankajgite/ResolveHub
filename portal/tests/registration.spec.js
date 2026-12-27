import { test, expect } from '@playwright/test'

const id = '24bde639-8cd7-4bde-9c5f-f682f9125564'
const path = '/api/v1/auth/staff/'
const details = {
  organizationName: 'Acme', organizationSlug: 'acme-inc', contactEmail: 'contact@example.org',
  adminName: 'Test User', adminEmail: 'admin@example.org', password: 'test-only-example',
}

async function fill(page) {
  for (const [key, value] of Object.entries({ ...details, confirmPassword: details.password })) {
    await page.locator('#' + key).fill(['adminEmail','organizationSlug'].includes(key) ? value.toUpperCase() : value)
  }
}

test('validation and duplicate registration', async ({page}) => {
  await page.route('**/api/**', route => route.fulfill({status:409, json:{code:'REGISTRATION_CONFLICT'}}))
  await page.goto('/')
  await page.locator('.primary').click()
  await expect(page.locator('[aria-invalid=true]')).toHaveCount(7)
  await fill(page)
  await page.locator('#organizationSlug').fill('invalid--slug')
  await page.locator('#confirmPassword').fill('mismatch')
  await page.locator('.primary').click()
  await expect(page.getByText('Passwords must match.')).toBeVisible()
  await expect(page.locator('#organizationSlug')).toHaveAttribute('aria-invalid','true')
  await fill(page)
  await page.locator('.primary').click()
  await expect(page.getByRole('alert')).toContainText('already in use')
})

for (const width of [1440, 390]) {
  test('registration to verification at ' + width, async ({page}) => {
    await page.setViewportSize({width, height: 900})
    await page.clock.install()
    const calls = []
    let release
    const delay = new Promise(resolve => { release = resolve })
    await page.route('**/api/**', async route => {
      const req = route.request()
      const url = new URL(req.url()).pathname
      const data = req.postDataJSON()
      calls.push([req.method(), url, data])
      if (url === path + 'register') {
        await delay
        return route.fulfill({status:202,json:{code:'VERIFICATION_PENDING',registrationId:id}})
      }
      if (url === path + 'resend-verification') return route.fulfill({status:202,json:{code:'RESEND_ACCEPTED'}})
      if (data.code === '012345') return route.fulfill({status:200,json:{code:'EMAIL_VERIFIED'}})
      return route.fulfill({status:400,json:{code:'INVALID_OR_EXPIRED_CODE'}})
    })
    await page.goto('/register')
    await expect(page.locator('#organizationName')).toBeVisible()
    await page.screenshot({path:test.info().outputPath('registration.png'),fullPage:true})
    const primary = page.locator('.primary')
    await fill(page)
    await primary.click()
    await expect(primary).toBeDisabled()
    await expect(primary).toContainText('Creating')
    release()
    await expect(page).toHaveURL(/verify-email$/)
    expect(calls[0]).toEqual(['POST',path+'register',details])
    await page.reload()
    await expect(page.locator('#code')).toBeVisible()
    const resend = page.getByRole('button',{name:/Resend/})
    await expect(resend).toBeDisabled()
    await page.locator('#code').fill('12')
    await primary.click()
    await expect(page.getByRole('alert')).toContainText('six digits')
    await page.locator('#code').fill('777777')
    await primary.click()
    await expect(page.getByRole('alert')).toContainText('invalid or expired')
    const storage = await page.evaluate(() => JSON.stringify([sessionStorage,localStorage]))
    expect(storage).not.toContain(details.password)
    expect(storage).not.toContain('777777')
    await page.clock.fastForward(61000)
    await resend.click()
    await expect(page.getByText(/Resend requested/)).toBeVisible()
    await expect(resend).toBeDisabled()
    expect(calls[2]).toEqual(['POST',path+'resend-verification',{registrationId:id}])
    await page.locator('#code').fill('012345')
    await primary.click()
    await expect(page.getByRole('heading',{name:'Workspace ready'})).toBeVisible()
    expect(calls[3]).toEqual(['POST',path+'verify-email',{registrationId:id,code:'012345'}])
    expect(await page.evaluate(() => sessionStorage.getItem('resolvehub.pending'))).toBeNull()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
  })
}

