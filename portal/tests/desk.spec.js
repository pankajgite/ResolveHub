import {test,expect} from '@playwright/test'

test('admin manages application categories and reads scoped ticket history',async({page})=>{
  const user={staffId:'staff',membershipId:'actor',organizationName:'Payroll',displayName:'Owner',roles:['ORG_ADMIN'],
    permissions:['APPLICATION_MANAGE','TICKET_CATEGORY_READ','TICKET_CATEGORY_MANAGE','TICKET_READ']}
  let rows=[]
  const ticket={reference:'RH-000001',id:'t',title:'Login failed',category:'Login',priority:'MEDIUM',status:'OPEN',
    createdAt:'2026-12-30',description:'Cannot sign in',history:[{newStatus:'OPEN',occurredAt:'2026-12-30'}]}
  page.on('dialog',d=>d.accept())
  await page.route('**/api/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname
    const send=json=>route.fulfill({json})
    if(path.endsWith('/csrf'))return send({headerName:'X-XSRF-TOKEN',token:'fixture'})
    if(path.endsWith('/refresh'))return send({accessToken:'access',user})
    if(path.endsWith('/staff/me'))return send(user)
    expect(req.headers().authorization).toBe('Bearer access')
    if(path.endsWith('/applications'))return send({items:[{id:'a',name:'Payroll'}],total:1})
    expect(path).toContain('/helpdesk/applications/a/')
    if(path.endsWith('/tickets/t'))return send(ticket)
    if(path.endsWith('/tickets'))return send({items:[ticket],total:1})
    if(req.method()==='POST')rows=[{...req.postDataJSON(),id:'c',status:'ACTIVE'}]
    if(req.method()==='PATCH')Object.assign(rows[0],req.postDataJSON())
    return send({items:rows,total:rows.length})
  })
  await page.goto('/dashboard/categories')
  const click=name=>page.getByRole('button',{name,exact:true}).click()
  await click('Create category')
  await page.getByLabel('Category name').fill('Login')
  await page.getByLabel('Slug').fill('login')
  await click('Save category')
  await click('Edit')
  await page.getByLabel('Category name').fill('Access')
  await click('Save category')
  await expect(page.getByText('Access',{exact:true})).toBeVisible()
  await click('Deactivate')
  await expect(page.getByRole('cell',{name:'INACTIVE'})).toBeVisible()
  await page.getByRole('link',{name:'Tickets',exact:true}).click()
  await page.getByLabel('Priority',{exact:true}).selectOption('MEDIUM')
  await click('RH-000001')
  await expect(page.getByText('Cannot sign in')).toBeVisible()
  await expect(page.getByText('Status history')).toBeVisible()
})
