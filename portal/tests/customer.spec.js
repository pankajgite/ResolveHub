import { test, expect } from '@playwright/test'
import { createServer } from 'vite'

let server
const originalMode=process.env.NODE_ENV
test.beforeAll(async()=>{
  process.env.NODE_ENV='development'
  server=await createServer({server:{host:'127.0.0.1',port:5196,strictPort:true}})
  await server.listen()
})
test.afterAll(async()=>{
  await server?.close()
  if (originalMode===undefined) delete process.env.NODE_ENV
  else process.env.NODE_ENV=originalMode
})

test('production preview excludes the customer demo',async({page})=>{
  await page.goto('/customer-demo')
  await expect(page).toHaveURL(/register$/)
  await expect(page.getByText('Start guest session')).toHaveCount(0)
})

test('guest email conversion stays in memory and logout clears the session',async({page})=>{
  page.on('pageerror',e=>{throw e})
  await page.setViewportSize({width:390,height:850})
  let verified=false
  const session=()=>({sessionType:verified?'EMAIL_VERIFIED':'GUEST',expiresAt:'2030-05-01T00:00:00Z'})
  const token=()=>verified?'verified-fixture':'guest-fixture'
  await page.route('**/api/**',async route=>{
    const req=route.request()
    const path=new URL(req.url()).pathname.split('/auth/')[1]
    const send=(json,status=200)=>route.fulfill({json,status})
    expect(req.method()).toBe('POST')
    expect(req.headers().origin).toBe('http://127.0.0.1:5196')
    if(path==='guest') {
      expect(req.headers().authorization).toBeUndefined()
      return send({accessToken:token(),session:session()})
    }
    expect(req.headers().authorization).toBe('Bearer '+token())
    if(req.url().includes('/helpdesk/')) {
      expect(verified).toBeTruthy()
      expect(req.headers().authorization).toBe('Bearer '+token())
      const ticket={id:'ticket',title:'Locked out',reference:'RH-000001',priority:'MEDIUM',category:'Access',status:'OPEN',createdAt:'2026-12-30',history:[{newStatus:'OPEN',occurredAt:'2026-12-30'}]}
      if(req.url().endsWith('/categories')) return send({items:[{id:'cat',name:'Access'}],total:1})
      if(req.url().endsWith('/tickets')) {
        expect(req.headers()['idempotency-key']).toBeTruthy()
        expect(req.postDataJSON().categoryId).toBe('cat')
        return send(ticket,201)
      }
      if(req.url().endsWith('/view')) return send(ticket)
      return send({items:[ticket],total:1})
    }
    if(path==='otp/request') return send({challengeId:'test-id'},202)
    if(path==='otp/verify') {
      expect(req.postDataJSON().challengeId).toBe('test-id')
      if(req.postDataJSON().code!=='012345') return send({},400)
      verified=true
      return send({accessToken:token(),session:session()})
    }
    if(path==='customer/context') return send(session())
    if(path==='customer/logout') return route.fulfill({status:204})
    throw Error('Unexpected API request')
  })
  await page.goto('http://127.0.0.1:5196/customer-demo')
  await expect(page.getByLabel('Public widget key')).toBeVisible({timeout:30000})
  const click=name=>page.getByRole('button',{name,exact:true}).click()
  const clean=async()=>{
    expect(await page.evaluate(()=>JSON.stringify([localStorage,sessionStorage,location.href,document.body.innerText]))).not.toMatch(/guest-fixture|verified-fixture/)
  }
  await page.getByLabel('Public widget key').fill('rh_pk_fixture')
  await click('Start guest session')
  await expect(page.getByRole('heading',{name:'GUEST'})).toBeVisible()
  await clean()
  await page.getByLabel('Email address').fill('customer@example.org')
  await click('Request code')
  await page.getByLabel('Six-digit code').fill('111111')
  await click('Verify and convert guest')
  await expect(page.getByRole('alert')).toBeVisible()
  await page.getByLabel('Six-digit code').fill('012345')
  await click('Verify and convert guest')
  await expect(page.getByText('EMAIL_VERIFIED')).toBeVisible()
  await click('Check session')
  await expect(page.getByText('Session checked.')).toBeVisible()
  await clean()
  page.on('dialog',dialog=>dialog.accept())
  await page.getByLabel('Ticket title').fill('Locked out')
  await page.getByLabel('Ticket description').fill('Please help')
  await page.getByLabel('Ticket category').selectOption('cat')
  await click('Submit ticket')
  await expect(page.getByText('Created RH-000001')).toBeVisible()
  await click('RH-000001')
  await expect(page.getByText('Status history')).toBeVisible()
  await click('Log out')
  await expect(page.getByLabel('Public widget key')).toBeVisible()
})
