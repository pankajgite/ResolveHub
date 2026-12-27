import { test, expect } from '@playwright/test'

const user = {staffId:'staff',displayName:'Alex Morgan',email:'alex@example.org',
  organizationName:'Acme Support',organizationSlug:'acme',roles:['ORG_ADMIN'],permissions:['TENANT_READ']}

async function fixture(page, initial = false) {
  const state = { session: initial, refreshes: 0, expired: false, fail: false, logouts: 0 }
  await page.route('**/api/v1/auth/staff/**', async route => {
    const request = route.request()
    const endpoint = request.url().split('/').pop()
    const reply = (json, status = 200) => route.fulfill({status, json})
    const deny = () => reply({code:'UNAUTHORIZED'},401)
    const token = () => 'test-access-' + state.refreshes
    if (endpoint === 'csrf') return reply({token:'test-csrf',headerName:'X-XSRF-TOKEN'})
    if (endpoint === 'me') {
      if (!state.session || state.expired || request.headers().authorization !== 'Bearer ' + token()) return deny()
      return reply(user)
    }
    expect(request.headers()['x-xsrf-token']).toBe('test-csrf')
    if (endpoint === 'login') {
      const data = request.postDataJSON()
      if (data.email !== user.email || data.organizationSlug !== 'acme' || data.password !== 'example-input') return deny()
      state.session = true
      return reply({accessToken:token(),user})
    }
    if (endpoint === 'refresh') {
      state.refreshes++
      if (!state.session || state.fail) return deny()
      state.expired = false
      return reply({accessToken:token(),user})
    }
    if (endpoint === 'logout') {
      state.session = false
      state.logouts++
      return route.fulfill({status:204})
    }
    return deny()
  })
  return state
}

test('requires login, validates fields and handles rejected credentials', async ({page}) => {
  await fixture(page)
  await page.goto('/dashboard')
  await expect(page).toHaveURL(/login$/)
  await page.locator('.primary').click()
  await expect(page.locator('[aria-invalid=true]')).toHaveCount(3)
  await page.locator('#email').fill(user.email)
  await page.locator('#organizationSlug').fill('acme')
  await page.locator('#password').fill('incorrect')
  await page.locator('.primary').click()
  await expect(page.getByRole('alert')).toContainText('Unable to sign in')
  await page.getByRole('link',{name:'Create a workspace'}).click()
  await expect(page).toHaveURL(/register$/)
})

for (const width of [1440,390]) {
  test('login, reload and logout at ' + width, async ({page}) => {
    const state = await fixture(page)
    await page.setViewportSize({width,height:900})
    await page.goto('/login')
    await page.locator('#organizationSlug').fill(' Acme ')
    await page.locator('#email').fill('Alex@example.org')
    await page.locator('#password').fill('example-input')
    await page.locator('.primary').click()
    await expect(page).toHaveURL(/dashboard$/)
    await expect(page.getByText('ORG_ADMIN')).toBeVisible()
    await page.reload()
    await expect(page.getByText(user.email)).toBeVisible()
    expect(state.refreshes).toBe(1)
    expect(await page.evaluate(() => JSON.stringify([sessionStorage,localStorage]))).not.toContain('test-access')
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
    await page.getByRole('button',{name:'Sign out'}).click()
    await expect(page).toHaveURL(/login$/)
    expect(state.logouts).toBe(1)
    await page.goto('/dashboard')
    await expect(page).toHaveURL(/login$/)
  })
}

test('expired access uses one refresh and failed refresh returns to login', async ({page}) => {
  const state = await fixture(page,true)
  await page.goto('/dashboard')
  await expect(page.getByText(user.email)).toBeVisible()
  state.expired = true
  const retried = page.waitForResponse(r => r.url().endsWith('/me') && r.status() === 200)
  await page.evaluate(() => { window.dispatchEvent(new Event('focus')); window.dispatchEvent(new Event('focus')) })
  await retried
  expect(state.refreshes).toBe(2)
  state.fail = state.expired = true
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(page).toHaveURL(/login$/)
  expect(state.refreshes).toBe(3)
})
