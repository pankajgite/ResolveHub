import {test,expect} from '@playwright/test'

async function setup(page,admin) {
  const user={staffId:'actor',membershipId:'member',organizationName:'Test',displayName:'Staff',
    roles:admin?['ORG_ADMIN']:[],permissions:admin?['APPLICATION_MANAGE','TICKET_READ','TICKET_ROUTE_MANAGE','TICKET_ASSIGN']:[]}
  const app={id:'app',name:'Payroll',status:'ACTIVE'}
  const team={id:'team',name:'Payroll support',roles:['SUPPORT_AGENT','TEAM_LEAD'],applications:[app],status:'ACTIVE'}
  const row={id:'one',version:1,reference:'RH-000001',title:'Access',category:'Login',priority:'HIGH',status:'OPEN',
    routedTeamId:'team',queueReason:'AUTOMATIC_DISABLED',history:[],createdAt:'2026-12-31'}
  let assigned=!admin
  page.on('dialog',d=>d.accept())
  await page.route('**/api/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname
    const send=json=>route.fulfill({json})
    if(path.endsWith('/csrf'))return send({headerName:'X-XSRF-TOKEN',token:'fixture'})
    if(path.endsWith('/refresh'))return send({accessToken:'access',user})
    if(path.endsWith('/staff/me'))return send(user)
    expect(req.headers().authorization).toBe('Bearer access')
    if(path.endsWith('/applications'))return send({items:[app],total:1})
    if(path.endsWith('/teams')||path.endsWith('/my-teams'))return send([team])
    if(path.endsWith('/my-availability'))return send({maxActiveTickets:3})
    if(path.endsWith('/members'))return send({items:[{membershipId:'member',displayName:'Jamie'}],total:1})
    if(path.endsWith('/categories'))return send({items:[{id:'cat',name:'Login'}],total:1})
    if(path.endsWith('/routing')) {
      if(req.method()==='PUT')expect(req.postDataJSON()).toEqual({automatic:true,defaultTeamId:'team'})
      return send({settings:{automatic:false},mappings:[]})
    }
    if(path.endsWith('/candidates'))return send([{membershipId:'member',maxActiveTickets:3,activeCount:0}])
    if(path.endsWith('/assignments')){
      if(req.method()==='POST'){
        expect(req.postDataJSON()).toMatchObject({membershipId:'member',teamId:'team',version:1})
        assigned=true
      }
      return send([])
    }
    if(!admin)expect(url.searchParams.get('teamId')).toBe('team')
    const item=assigned?{...row,status:'ASSIGNED',assignedMembershipId:'member',assignedAt:row.createdAt,queueReason:null}:row
    return send(path.endsWith('/work')?{items:[item],total:1,activeCount:1}:item)
  })
}
test('administrator saves routing and assigns from the pending queue',async({page})=>{
  await setup(page,true)
  await page.goto('/dashboard/tickets')
  await page.getByText('Routing settings').click()
  await page.getByLabel('Default team').selectOption('team')
  await page.getByLabel('Automatic assignment').check()
  await page.getByText('Save defaults').click()
  await expect(page.getByRole('status')).toContainText('Routing saved')
  await page.getByText('Pending queue').click()
  await page.getByText('RH-000001').click()
  await page.getByRole('button',{name:'Assign',exact:true}).click()
  await page.getByLabel('Agent · active / capacity').selectOption('member')
  await page.getByText('Confirm assign').click()
  await expect(page.getByRole('cell',{name:'ASSIGNED',exact:true})).toBeVisible()
})
test('mobile personal workload and lead queue stay scoped',async({page})=>{
  await page.setViewportSize({width:390,height:850})
  await setup(page,false)
  await page.goto('/dashboard/my-tickets')
  await expect(page.getByText(/Active across/)).toContainText('1 / 3')
  await page.getByText('RH-000001').click()
  await expect(page.getByText(/Assigned to you/)).toBeVisible()
  await expect(page.getByRole('button',{name:'Reassign'})).toHaveCount(0)
  await page.getByLabel('Team and application').selectOption({index:1})
  await page.getByText('RH-000001').click()
  await expect(page.getByRole('button',{name:'Reassign'})).toBeVisible()
})
