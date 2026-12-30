import { test, expect } from '@playwright/test'

const org = {name:'Example',contactEmail:'team@example.org',slug:'example',status:'ACTIVE'}
const user = {staffId:'staff',membershipId:'own',organizationName:org.name,organizationSlug:org.slug,
  email:'admin@example.org',displayName:'Alex',roles:['ORG_ADMIN'],permissions:['TENANT_READ','TENANT_MANAGE','STAFF_MANAGE']}

async function setup(page, allowed = true) {
  const state = { allowed, invited: false, status:'ACTIVE', q:'', name:org.name }
  await page.route('**/api/**', async route => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    const send = json => route.fulfill({json})
    const actor = state.allowed ? user : {...user,roles:[],permissions:[]}
    if (path.endsWith('/csrf')) return send({headerName:'X-XSRF-TOKEN',token:'csrf'})
    if (path.endsWith('/refresh')) return send({accessToken:'access',user:actor})
    if (path.endsWith('/auth/staff/me')) return send(actor)
    expect(req.headers().authorization).toBe('Bearer access')
    if (path.endsWith('/organizations/me')) {
      if (req.method()==='PATCH') {
        expect(Object.keys(req.postDataJSON()).sort()).toEqual(['contactEmail','name'])
        state.name = req.postDataJSON().name
      }
      return send({...org,name:state.name})
    }
    if (path.endsWith('/staff')) {
      if (!state.allowed) return route.fulfill({status:403,json:{code:'FORBIDDEN'}})
      state.q = url.searchParams.get('search')
      const items = [{membershipId:'other',displayName:'Rahul',email:'rahul@example.org',status:state.status,roles:[]}]
        .filter(m => m.displayName.toLowerCase().includes(state.q))
      return send({items,total:items.length})
    }
    if (path.endsWith('/invitations')) {
      if (state.invited) return route.fulfill({status:409,json:{code:'MEMBERSHIP_CONFLICT'}})
      state.invited = true
      return send({code:'INVITATION_PENDING'})
    }
    if (path.endsWith('/other/status')) {
      state.status = req.postDataJSON().status
      return route.fulfill({status:204})
    }
    return route.fulfill({status:404})
  })
  return state
}

test('organization settings and read-only fields',async ({page})=>{
  const state = await setup(page)
  await page.goto('/dashboard/organization')
  await expect(page.locator('#slug')).toHaveAttribute('readonly','')
  await expect(page.locator('#status')).toHaveAttribute('readonly','')
  await page.locator('#name').fill('Example Co')
  await page.getByText('Save changes').click()
  await expect(page.getByText('Organization updated.')).toBeVisible()
  expect(state.name).toBe('Example Co')
})

test('a directory denial refreshes revoked permissions immediately', async ({page}) => {
  const state = await setup(page)
  await page.goto('/dashboard/staff')
  await expect(page.getByText('Rahul', {exact:true})).toBeVisible()
  state.allowed = false
  await page.getByLabel('Search staff').fill('rah')
  await expect(page.getByText('Your account')).toBeVisible()
  await expect(page.getByText('Staff Management')).toHaveCount(0)
})

test('staff without management permission see only their account',async ({page})=>{
  await setup(page,false)
  await page.goto('/dashboard/staff')
  await expect(page.getByText('Your account')).toBeVisible()
  await expect(page.getByText('Staff Management')).toHaveCount(0)
  await expect(page.getByText('Organization Settings')).toHaveCount(0)
})

for(const width of [1440,390]) test('staff search, lifecycle and invitations at '+width,async ({page})=>{
  await page.setViewportSize({width,height:900})
  const state = await setup(page)
  await page.goto('/dashboard/staff')
  const staffName = page.getByText('Rahul', {exact:true})
  await expect(staffName).toBeVisible()
  const search = page.getByLabel('Search staff')
  await search.fill('missing')
  await expect(page.getByText('No staff found.')).toBeVisible()
  await search.fill('rah')
  await expect(staffName).toBeVisible()
  expect(state.q).toBe('rah')
  page.on('dialog',dialog=>dialog.accept())
  await page.getByRole('button',{name:'Suspend'}).click()
  await expect(page.getByRole('button',{name:'Reactivate'})).toBeVisible()
  expect(state.status).toBe('SUSPENDED')
  for (let i=0;i<2;i++) {
    await page.getByRole('button',{name:'Invite staff'}).click()
    await page.locator('#displayName').fill('New person')
    await page.locator('#email').fill('new@example.org')
    await page.getByRole('button',{name:'Send invitation'}).click()
    if (!i) await expect(page.getByText(/Invitation pending/)).toBeVisible()
  }
  await expect(page.getByRole('alert')).toContainText('not eligible')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBe(width)
})

test('fragment is erased, invalid invitation can be retried and acceptance goes to login',async ({page})=>{
  let attempts=0
  const token='x'.repeat(43)
  await page.route('**/api/v1/auth/staff/accept-invitation',route=>{
    expect(route.request().postDataJSON().token===token).toBe(true)
    return ++attempts===1 ? route.fulfill({status:400,json:{code:'INVALID_INVITATION'}})
      : route.fulfill({json:{code:'INVITATION_ACCEPTED'}})
  })
  await page.goto('/accept-invitation#challengeId=fixture&token='+token)
  await expect(page).toHaveURL(/accept-invitation$/)
  await page.locator('#password').fill('example-input')
  await page.locator('#confirmation').fill('example-input')
  await page.locator('.primary').click()
  await expect(page.getByRole('alert')).toContainText('Invalid or expired')
  await page.locator('.primary').click()
  await expect(page).toHaveURL(/login$/)
  expect(await page.evaluate(()=>JSON.stringify([sessionStorage,localStorage]))).not.toContain(token)
})
