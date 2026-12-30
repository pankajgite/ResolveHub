import { test, expect } from '@playwright/test'

async function setup(page,admin=true) {
  const actor={staffId:'actor',membershipId:'self',displayName:'Sam',organizationName:'Corp',
    roles:admin?['ORG_ADMIN']:[],permissions:admin?['TEAM_MANAGE','STAFF_MANAGE','APPLICATION_MANAGE']:[]}
  const team={id:'team',name:'Technical Support',slug:'technical-support',status:'ACTIVE'}
  const app={id:'app',name:'Portal',slug:'portal',status:'ACTIVE'}
  const staff={membershipId:'member',displayName:'Alex',email:'alex@example.org',status:'ACTIVE',
    roles:[],membershipStatus:'ACTIVE',maxActiveTickets:null,available:false}
  let members=[],apps=[],available=false
  page.on('dialog',d=>d.accept())
  await page.route('**/api/**',async r=>{
    const req=r.request()
    const method=req.method()
    const path=new URL(req.url()).pathname.split('/api/v1/').pop()
    const send=(json,status=200)=>r.fulfill({json,status})
    const empty=()=>r.fulfill({status:204})
    const list=items=>send({items,total:items.length})
    if(path.endsWith('/csrf')) return send({headerName:'X-XSRF-TOKEN',token:'test'})
    if(path.endsWith('/refresh')) return send({user:actor,accessToken:'jwt'})
    if(path==='auth/staff/me') return send(actor)
    expect(req.headers().authorization).toBe('Bearer jwt')
    const key=path.replace('organizations/me/','')
    switch(key) {
      case 'teams':
        if(method==='POST') {
          if(req.postDataJSON().slug==='duplicate') return send({},409)
          expect(req.postDataJSON().slug).toBe(team.slug)
          return send(team,201)
        }
        return list([team])
      case 'teams/team': return send(team)
      case 'staff': return list([staff])
      case 'teams/team/members': return list(admin?members:[{...staff,roles:['TEAM_LEAD']}])
      case 'teams/team/members/member':
        members=method==='DELETE'?[]:[{...staff,roles:req.postDataJSON().roles}]
        return empty()
      case 'applications': return list([app])
      case 'applications/app': return send(app)
      case 'applications/app/teams': return send([team])
      case 'teams/team/applications': return send(apps)
      case 'teams/team/applications/app':
        apps=method==='DELETE'?[]:[app]
        return empty()
      case 'my-teams': return send([{...team,roles:['TEAM_LEAD'],applications:[app],canReadRoster:true},
        {...team,id:'other',name:'Billing',roles:['SUPPORT_AGENT'],applications:[],canReadRoster:false}])
      case 'my-availability':
        if(method==='PATCH') available=req.postDataJSON().available
        return send({available,maxActiveTickets:5})
      case 'staff/member/capacity':
      case 'staff/member/availability': Object.assign(staff,req.postDataJSON());return send(staff)
      default: throw Error('Unexpected route '+key)
    }
  })
}

for(const width of [1440,390]) test('manage team, roles and mappings at '+width,async({page})=>{
  await page.setViewportSize({width,height:940})
  await setup(page)
  const click=name=>page.getByRole('button',{name,exact:true}).click()
  await page.goto('/dashboard/teams')
  await click('Create Team')
  await page.getByLabel('Team name').fill('Technical Support')
  await page.getByLabel('Team slug').fill('duplicate')
  await click('Save team')
  await expect(page.getByRole('alert')).toContainText('duplicate')
  await page.getByLabel('Team slug').fill('technical-support')
  await click('Save team')
  await expect(page.getByRole('heading',{name:'Team overview'})).toBeVisible()
  await click('Members')
  await page.getByLabel('Active staff').selectOption('member')
  await page.getByLabel('Support agent').check()
  await click('Assign member')
  const row=page.locator('article').filter({hasText:'Alex'})
  await row.getByLabel('Team lead').check()
  await click('Save roles')
  await expect(row).toContainText('TEAM_LEAD')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBe(width)
  await click('Remove member')
  await expect(page.getByText('No members on this page.')).toBeVisible()
  await click('Applications')
  await page.getByLabel('Active application').selectOption('app')
  await click('Map application')
  await expect(page.getByRole('link',{name:'Portal'})).toBeVisible()
  await click('Remove mapping')
  await expect(page.getByText('No applications mapped.')).toBeVisible()
  await page.goto('/dashboard/applications/app')
  await click('Teams')
  await expect(page.getByRole('link',{name:'Technical Support'})).toBeVisible()
})

test('staff capacity and availability',async({page})=>{
  await setup(page)
  await page.goto('/dashboard/staff')
  await page.getByText('Configure',{exact:true}).click()
  await page.getByLabel('Maximum active tickets').fill('6')
  await page.getByRole('button',{name:'Save capacity'}).click()
  await expect(page.getByText('Maximum 6')).toBeVisible()
  await page.getByText('Configure',{exact:true}).click()
  await page.getByRole('button',{name:'Set available'}).click()
  await expect(page.getByText('Available',{exact:true})).toBeVisible()
})

test('staff only see scoped teams and lead roster',async({page})=>{
  await setup(page,false)
  await page.goto('/dashboard/my-teams')
  await expect(page.getByText('Maximum active tickets 5',{exact:false})).toBeVisible()
  await expect(page.getByRole('link',{name:'Teams',exact:true})).toHaveCount(0)
  await expect(page.getByText('SUPPORT_AGENT')).toBeVisible()
  await expect(page.getByRole('button',{name:'View roster'})).toHaveCount(1)
  await page.getByRole('button',{name:'Set available'}).click()
  await expect(page.getByRole('button',{name:'Set unavailable'})).toBeVisible()
  await page.getByRole('button',{name:'View roster'}).click()
  await expect(page.getByText('Alex')).toBeVisible()
  await expect(page.getByRole('button',{name:'Save roles'})).toHaveCount(0)
})
