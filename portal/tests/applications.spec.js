import { test, expect } from '@playwright/test'

const route = '/dashboard/applications'
const app = {id:'app', name:'HR Portal',slug:'hr-portal', status:'ACTIVE',createdAt:'2026-01-01'}
const secret = 'fixture-only-backend-value'
async function setup(page, permissions=['APPLICATION_MANAGE','API_KEY_ROTATE']) {
  const user = {membershipId:'member',staffId:'staff',displayName:'Admin',organizationName:'Example',roles:['ORG_ADMIN'],permissions}
  let keys = [{id:'pk',kind:'PUBLIC_WIDGET',publicValue:'public-fixture',status:'ACTIVE'},
              {id:'sk',kind:'SECRET_API',status:'ACTIVE'}]
  let origins = []
  let config = {displayName:'Support',welcomeMessage:'Welcome',enabled:false,theme:{primaryColor:'#2563EB',position:'BOTTOM_RIGHT'}}
  const state = {writes:0}
  page.on('dialog',dialog=>dialog.accept())
  await page.route('**/api/**', async r=>{
    const request = r.request()
    const url = new URL(request.url())
    const path = url.pathname
    const method = request.method()
    const send = (json,status=200)=>r.fulfill({json,status})
    if (path.endsWith('/csrf')) return send({headerName:'X-XSRF-TOKEN',token:'fixture'})
    if (path.endsWith('/refresh')) return send({accessToken:'access',user})
    if (path.endsWith('/staff/me')) return send(user)
    expect(request.headers().authorization).toBe('Bearer access')
    if (method!=='GET') state.writes++
    if (path.endsWith('/applications')) {
      if (method==='POST') {
        expect(request.postDataJSON().slug).toBe(app.slug)
        return send({application:app,secret},201)
      }
      const items = [app].filter(a=>a.slug.includes(url.searchParams.get('search')))
      return send({items,total:items.length})
    }
    if (path.endsWith('/app')) return send(app)
    if (path.endsWith('/keys')) return send(keys)
    if (path.endsWith('/rotate')) {
      keys[1].status='REVOKED'
      keys.push({id:'new',kind:'SECRET_API',status:'ACTIVE'})
      return send({key:keys[2],secret:secret+'-rotated'},201)
    }
    if (path.endsWith('/revoke')) {
      keys[2].status='REVOKED'
      return r.fulfill({status:204})
    }
    if (path.endsWith('/origins')) {
      if(method==='GET') return send(origins)
      const origin = request.postDataJSON().origin
      if (origin.includes('*')) return send({},400)
      origins=[{origin,id:'site'}]
      return send(origins[0],201)
    }
    if (method==='DELETE') { origins=[]; return r.fulfill({status:204}) }
    if (path.endsWith('/widget-config')) {
      if(method==='PUT') config=request.postDataJSON()
      return send(config)
    }
    throw Error('Unexpected application request')
  })
  return state
}

for(const width of [1440,390]) test('application lifecycle at '+width, async ({page})=>{
  await page.setViewportSize({width,height:920})
  const state=await setup(page)
  const click = name=>page.getByRole('button',{name,exact:true}).click()
  await page.goto(route)
  await expect(page.getByRole('link',{name:'HR Portal'})).toBeVisible()
  await page.getByLabel('Search applications').fill('absent')
  await expect(page.getByText('No applications found.')).toBeVisible()
  await click('Create Application')
  await page.locator('#name').fill(app.name)
  await page.locator('#slug').fill(app.slug)
  await click('Create and issue keys')
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText(secret)
  await click('Done')
  await expect(page.locator('#slug')).toBeDisabled()
  await expect(page.getByText(secret)).toHaveCount(0)
  await click('Integration Keys')
  await expect(page.getByText('public-fixture')).toBeVisible()
  await click('Rotate secret backend key')
  await expect(dialog).toContainText(secret+'-rotated')
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  expect(await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage,location.href]))).not.toContain(secret)
  await click('Revoke secret backend key')
  await expect(page.getByText('Issue secret backend key')).toBeVisible()
  await click('Allowed Origins')
  await page.locator('#origin').fill('https://*.example.org')
  await click('Add origin')
  await expect(page.getByRole('alert')).toBeVisible()
  await page.locator('#origin').fill('https://hr.example.org')
  await click('Add origin')
  await click('Remove')
  await expect(page.getByText('No origins configured.')).toBeVisible()
  await page.locator('#origin').fill('https://hr.example.org')
  await click('Add origin')
  await expect(page.getByText('Remove',{exact:true})).toBeVisible()
  await click('Widget Settings')
  await page.locator('#displayName').fill('Help desk')
  await page.getByLabel('Enable widget').check()
  await click('Save widget')
  await expect(page.getByText('Changes saved.')).toBeVisible()
  await expect(page.locator('.sample')).toContainText('Help desk')
  await click('Integration Guide')
  await expect(page.getByText(/Illustrative only/)).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBe(width)
  expect(state.writes).toBe(8)
})

test('does not replay a creation after a 401',async ({page})=>{
  await setup(page)
  let attempts = 0
  await page.route('**/organizations/me/applications',route=>{
    if (route.request().method()!=='POST') return route.fallback()
    attempts++
    return route.fulfill({status:401,json:{code:'UNAUTHORIZED'}})
  })
  await page.goto(route)
  await page.getByRole('button',{name:'Create Application'}).click()
  await page.locator('#name').fill(app.name)
  await page.locator('#slug').fill(app.slug)
  await page.getByRole('button',{name:'Create and issue keys'}).click()
  await expect(page.getByRole('alert')).toContainText('Session')
  expect(attempts).toBe(1)
})

test('application permissions gate navigation and issuance',async ({page})=>{
  const permissions=[]
  await setup(page,permissions)
  await page.goto(route)
  await expect(page.getByText('Your account')).toBeVisible()
  await expect(page.getByRole('link',{name:'Applications'})).toHaveCount(0)
  permissions.push('APPLICATION_MANAGE')
  await page.goto(route)
  await page.getByRole('link',{name:'HR Portal'}).click()
  await page.getByRole('button',{name:'Integration Keys'}).click()
  await expect(page.getByText('public-fixture')).toBeVisible()
  await expect(page.getByRole('button',{name:/Rotate|Revoke/})).toHaveCount(0)
})
