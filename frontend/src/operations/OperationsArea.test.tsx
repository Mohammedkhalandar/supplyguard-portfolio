// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { OperationsContent } from './OperationsArea'
import { api, ApiError } from '../suppliers/api'

vi.mock('../suppliers/api',async importOriginal=>{
  const original=await importOriginal<typeof import('../suppliers/api')>()
  return {...original,api:vi.fn()}
})
const request=vi.mocked(api)
const workspace={id:'workspace-test',name:'Example workspace',role:'PROCUREMENT'}
const data={counts:{eligible:2,ineligible:3,suspended:1,pendingReview:4,pending:5,overdue:1,missing:6,expired:1,
  expiring:2,evaluatedAt:'2026-11-01T00:00:00Z'},coverage:[],workload:[],risk:[],trend:[],expiry:[],activity:[]}
const renderWorkspace=(role=workspace.role)=>render(<MemoryRouter><OperationsContent workspace={{...workspace,role}} /></MemoryRouter>)

beforeEach(()=>{
  vi.stubGlobal('matchMedia',vi.fn().mockImplementation(()=>({matches:true,addEventListener:vi.fn(),removeEventListener:vi.fn(),
    addListener:vi.fn(),removeListener:vi.fn()})))
  Object.defineProperties(HTMLDialogElement.prototype,{
    showModal:{configurable:true,value:function(this:HTMLDialogElement){this.setAttribute('open','')}},
    close:{configurable:true,value:function(this:HTMLDialogElement){this.removeAttribute('open')}},
  })
  request.mockReset()
  request.mockImplementation(async path=>{
    if(path.endsWith('/notifications/email-preference')) return {enabled:false,canEnable:true,deliveryEnabled:false}
    if(path.includes('/notifications')) return {items:[],unread:0}
    if(path.includes('/records')) return [{supplierId:'supplier-1',name:'River Components',detail:'Insurance',documentId:null}]
    return data
  })
})
afterEach(()=>{cleanup();vi.unstubAllGlobals()})

describe('operations dashboard',()=>{
  it('renders server counts and opens the matching drill-down',async()=>{
    renderWorkspace()
    const missing=await screen.findByRole('button',{name:/^6 Missing evidence/})
    expect(missing.textContent).toContain('Missing evidence')
    fireEvent.click(missing)
    const dialog=screen.getByRole('dialog',{name:'Missing evidence'})
    expect((await within(dialog).findByRole('link',{name:'River Components'})).getAttribute('href')).toBe('/documents/workspace-test?supplier=supplier-1')
    expect(request.mock.calls.some(([path])=>path.includes('filter=MISSING'))).toBe(true)
  })

  it('submits the selected expiration window to the backend',async()=>{
    renderWorkspace()
    await screen.findByRole('button',{name:/^2 Expiring certificates/})
    fireEvent.change(screen.getByRole('combobox',{name:'Certificate window'}),{target:{value:'7'}})
    await waitFor(()=>expect(request.mock.calls.some(([path])=>path.endsWith('/dashboard?days=7'))).toBe(true))
    expect(await screen.findByText('Within 7 days')).toBeTruthy()
  })

  it('shows loading, a server problem, and a real retry result',async()=>{
    let rejectRequest:(error:Error)=>void=()=>{}
    let first=true
    request.mockImplementation(async path=>{
      if(path.endsWith('/notifications/email-preference')) return {enabled:false,canEnable:true,deliveryEnabled:false}
      if(path.includes('/notifications')) return {items:[],unread:0}
      if(first){first=false;return new Promise((_,reject)=>{rejectRequest=reject})}
      return data
    })
    renderWorkspace()
    expect(screen.getByText('Loading operations metrics…')).toBeTruthy()
    rejectRequest(new ApiError('Analytics unavailable.',503))
    const problem=await screen.findByRole('alert')
    expect(problem.textContent).toContain('Analytics unavailable.')
    fireEvent.click(within(problem).getByRole('button',{name:'Try again'}))
    expect(await screen.findByRole('button',{name:/^2 Eligible suppliers/})).toBeTruthy()
  })

  it('offers linked suppliers the inbox without requesting employee analytics',async()=>{
    renderWorkspace('SUPPLIER')
    expect(await screen.findByRole('heading',{name:'Workspace notifications'})).toBeTruthy()
    await screen.findByRole('button',{name:'Notifications (0 unread)'})
    expect(request.mock.calls.some(([path])=>path.includes('/dashboard'))).toBe(false)
  })

  it('marks a notification read and labels local email preview accurately',async()=>{
    let read=false
    request.mockImplementation(async(path,options)=>{
      if(options?.method==='PUT'){read=true;return undefined}
      if(path.endsWith('/notifications/email-preference')) return {enabled:false,canEnable:true,deliveryEnabled:false}
      if(path.includes('/notifications')) return {unread:read?0:1,items:[{id:'notice-1',supplierId:'supplier-1',kind:'EVIDENCE_EXPIRING',
        deliveredAt:'2026-11-01T00:00:00Z',readAt:read?'2026-11-01T00:01:00Z':null}]}
      return data
    })
    renderWorkspace()
    fireEvent.click(await screen.findByRole('button',{name:'Notifications (1 unread)'}))
    const dialog=screen.getByRole('dialog',{name:'Notifications'})
    fireEvent.click(await within(dialog).findByRole('button',{name:'Email preview'}))
    expect(within(dialog).getByText('No email was sent.')).toBeTruthy()
    fireEvent.click(within(dialog).getByRole('button',{name:'Mark as read'}))
    expect(await screen.findByRole('button',{name:'Notifications (0 unread)'})).toBeTruthy()
    await waitFor(()=>expect(within(dialog).queryByRole('button',{name:'Mark as read'})).toBeNull())
  })

  it('loads and saves explicit email consent without claiming local delivery',async()=>{
    let enabled=false
    request.mockImplementation(async(path,options)=>{
      if(path.endsWith('/notifications/email-preference')){
        if(options?.method==='PUT'){enabled=JSON.parse(String(options.body)).enabled;return {enabled,canEnable:true,deliveryEnabled:false}}
        return {enabled,canEnable:true,deliveryEnabled:false}
      }
      if(path.includes('/notifications')) return {items:[],unread:0}
      return data
    })
    renderWorkspace()
    fireEvent.click(await screen.findByRole('button',{name:'Notifications (0 unread)'}))
    const dialog=screen.getByRole('dialog',{name:'Notifications'})
    expect(await within(dialog).findByText(/no email is sent while delivery is disabled/)).toBeTruthy()
    const consent=within(dialog).getByRole('checkbox',{name:'Send workspace notices to my verified account email'})
    fireEvent.click(consent)
    await waitFor(()=>expect(enabled).toBe(true))
    expect(request.mock.calls.some(([path,options])=>path.endsWith('/notifications/email-preference')&&options?.method==='PUT')).toBe(true)
  })
})
