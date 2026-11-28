import { useEffect, useState } from 'react'
import { Link, Navigate, Route, Routes, useNavigate, useParams, useSearchParams } from 'react-router'
import { Activity, Bell, CalendarClock, CheckCircle2, ClipboardCheck, FileWarning, RefreshCw, ShieldAlert } from 'lucide-react'
import { motion, useReducedMotion } from 'motion/react'
import { AuthGate } from '../suppliers/SupplierArea'
import { signOut } from '../suppliers/auth'
import { api } from '../suppliers/api'
import { Dialog, Loading, Problem } from '../suppliers/ui'
import { useResource } from '../suppliers/useResource'
import './operations.css'

const ROOT = '/v1/operations'
type Workspace = {id:string;name:string;role:string}
type Counts = {eligible:number;ineligible:number;suspended:number;pendingReview:number;pending:number;overdue:number;missing:number;expired:number;expiring:number;evaluatedAt:string}
type Bucket = {label:string;total:number}
type Event = {id:string;supplierId:string|null;supplierName:string|null;actorId:string|null;kind:string;occurredAt:string}
type Dashboard = {counts:Counts;coverage:Bucket[];workload:Bucket[];risk:Bucket[];trend:Bucket[];expiry:Bucket[];activity:Event[]}
type RecordRow = {supplierId:string;name:string;detail:string;documentId:string|null}
type Notice = {id:string;supplierId:string;kind:string;deliveredAt:string;readAt:string|null}
type Inbox = {items:Notice[];unread:number}
type EmailPreference = {enabled:boolean;canEnable:boolean;deliveryEnabled:boolean}
const summary = [
  ['eligible','ELIGIBLE','Eligible suppliers',CheckCircle2],['ineligible','INELIGIBLE','Ineligible suppliers',ShieldAlert],
  ['suspended','SUSPENDED','Suspended suppliers',ShieldAlert],['pendingReview','PENDING_REVIEW','Pending eligibility',Activity],
  ['pending','PENDING','Pending approvals',ClipboardCheck],['overdue','OVERDUE','Overdue approvals',CalendarClock],
  ['missing','MISSING','Missing evidence',FileWarning],['expired','EXPIRED','Expired evidence',FileWarning],
  ['expiring','EXPIRING','Expiring certificates',CalendarClock],
] as const
const date = (value:string) => new Intl.DateTimeFormat(undefined,{dateStyle:'medium',timeStyle:'short'}).format(new Date(value))
const words = (value:string) => value.toLowerCase().replaceAll('_',' ').replace(/^./, c=>c.toUpperCase())
const notices: Record<string,string> = {
  EVIDENCE_EXPIRING:'Mandatory evidence expires within 30 days.',EVIDENCE_EXPIRED:'Mandatory evidence has expired.',
  INVITATION_CREATED:'A supplier invitation was created in your workspace.',REVIEWER_ASSIGNED:'An approval stage was assigned to you.',
  STEP_APPROVED:'A supplier approval stage was approved.',STEP_REJECTED:'A supplier approval stage was rejected.',
  STEP_CHANGES_REQUESTED:'Changes were requested on a supplier approval.',DOCUMENT_CORRECTIONS:'A reviewer requested evidence corrections.',
  SUPPLIER_SUSPENDED:'A supplier was suspended.',
}

export function OperationsArea(){return <AuthGate><Workspaces /></AuthGate>}

function Workspaces(){
  const workspaces=useResource<Workspace[]>(ROOT+'/workspaces')
  if(workspaces.error) return <Problem error={workspaces.error} retry={workspaces.reload} />
  if(!workspaces.data) return <Loading>Loading operation workspaces…</Loading>
  if(!workspaces.data.length) return <div className="card supplier-message"><h1>Operations Command Center</h1><p>No workspace membership is available.</p></div>
  return <Routes><Route index element={<Navigate replace to={(workspaces.data.find(item=>item.role!=='SUPPLIER')??workspaces.data[0]!).id} />} />
    <Route path=":org" element={<WorkspaceView workspaces={workspaces.data} />} /></Routes>
}

function WorkspaceView({workspaces}:{workspaces:Workspace[]}){
  const {org}=useParams()
  const navigate=useNavigate()
  const workspace=workspaces.find(item=>item.id===org)
  if(!workspace) return <section className="card supplier-message"><h1>Workspace unavailable</h1><Link to="/operations">Choose your workspace</Link></section>
  return <section className="supplier-page operations-page">
    <div className="workspace-tools"><label>Workspace<select aria-label="Workspace" value={workspace.id}
      onChange={event=>void navigate('/operations/'+event.target.value)}>{workspaces.map(item=><option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
      <button className="button secondary" onClick={()=>void signOut()}>Sign out</button></div>
    <OperationsContent key={workspace.id} workspace={workspace} />
  </section>
}

export function OperationsContent({workspace}:{workspace:Workspace}){
  const [params,setParams]=useSearchParams()
  const [showInbox,setShowInbox]=useState(false)
  const days=['7','30','60','90'].includes(params.get('days')??'')?params.get('days')!:'30'
  const requested=params.get('filter')
  const chosen=summary.find(item=>item[1]===requested)
  const base=ROOT+'/'+workspace.id
  const employee=workspace.role!=='SUPPLIER'
  const dashboard=useResource<Dashboard>(employee?base+'/dashboard?days='+days:null)
  const inbox=useResource<Inbox>(base+'/notifications')
  const reduced=useReducedMotion()
  useEffect(()=>{
    const timer=window.setInterval(()=>{ if(document.visibilityState==='visible') inbox.reload() },30000)
    return ()=>clearInterval(timer)
  },[inbox.reload])
  function setFilter(key:string,value:string){
    const change=new URLSearchParams(params)
    if(value) change.set(key,value)
    else change.delete(key)
    setParams(change)
  }
  return <motion.div className="ops-layout" initial={reduced?false:{opacity:.8,y:4}} animate={{opacity:1,y:0}} transition={{duration:reduced?0:.18}}>
    <header className="supplier-page-heading ops-heading"><div>
      <p className="ops-kicker"><Activity size={16} aria-hidden="true" /> Compliance intelligence</p>
      <h1>{employee?'Operations Command Center':'Workspace notifications'}</h1><p>{workspace.name}</p>
    </div><div className="button-row">
      <button className="button secondary" onClick={()=>{dashboard.reload();inbox.reload()}}><RefreshCw size={17} aria-hidden="true" /> Refresh</button>
      <button className="button" onClick={()=>setShowInbox(true)}><Bell size={17} aria-hidden="true" /> Notifications{inbox.data?' ('+inbox.data.unread+' unread)':''}</button>
    </div></header>
    {employee&&<label className="ops-filter">Certificate window<select aria-label="Certificate window" value={days} onChange={event=>setFilter('days',event.target.value)}>
      {[7,30,60,90].map(value=><option key={value} value={value}>Next {value} days</option>)}
    </select></label>}
    {employee&&(dashboard.error?<Problem error={dashboard.error} retry={dashboard.reload} />:!dashboard.data?<Loading>Loading operations metrics…</Loading>:
      <DashboardView dashboard={dashboard.data} org={workspace.id} days={days} select={filter=>setFilter('filter',filter)} />)}
    {showInbox&&<InboxDialog key={workspace.id} base={base} org={workspace.id} close={()=>{setShowInbox(false);inbox.reload()}} changed={inbox.reload} />}
    {chosen&&employee&&<RecordsDialog key={chosen[1]+days} base={base} org={workspace.id} filter={chosen[1]} title={chosen[2]} days={days} close={()=>setFilter('filter','')} />}
  </motion.div>
}

function DashboardView({dashboard,org,days,select}:{dashboard:Dashboard;org:string;days:string;select:(filter:string)=>void}){
  const {counts}=dashboard
  const eligibleTotal=counts.eligible+counts.ineligible+counts.suspended+counts.pendingReview
  const eligibility=summary.slice(0,4).map(([key,filter,label])=>({label,total:counts[key],filter}))
  return <>
    <div className="section-heading"><h2>Workspace overview</h2><span>Evaluated {date(counts.evaluatedAt)}</span></div>
    <div className="ops-metrics">{summary.map(([key,filter,label,Icon])=><button type="button" key={key} className="card ops-metric"
      onClick={()=>select(filter)}>
      <span className="tile"><Icon size={18} aria-hidden="true" /></span><strong>{counts[key].toLocaleString()}</strong><span>{label}</span>
      <small>{key==='expiring'?'Within '+days+' days':key==='overdue'?'Pending for 7 days or longer':'View records'}</small>
    </button>)}</div>
    <div className="ops-panels">
      <Bars title="Supplier eligibility" subtitle={eligibleTotal+' suppliers in this workspace'} values={eligibility} select={select} />
      <Bars title="Mandatory evidence coverage" subtitle="Latest applicable evidence for each supplier" values={dashboard.coverage
        .map(item=>({...item,label:words(item.label),filter:['MISSING','EXPIRED'].includes(item.label)?item.label:undefined}))} select={select} />
      <Bars title="Reviewer workload" subtitle="Current active-policy approval stages" values={dashboard.workload} />
      <Bars title="Certificate expiry" subtitle={'Approved mandatory evidence in the next '+days+' days (UTC)'}
        values={dashboard.expiry.map(item=>({...item,filter:'EXPIRING'}))} select={select} />
      <Bars title="Recorded risk distribution" subtitle="Latest recorded score per assessed supplier" values={dashboard.risk} />
      <Bars title="Risk assessment activity" subtitle="Recorded snapshots by date in the last 30 days (UTC)" values={dashboard.trend} />
    </div>
    <ActivityView initial={dashboard.activity} org={org} />
  </>
}

function Bars({title,subtitle,values,select}:{title:string;subtitle:string;values:Array<Bucket&{filter?:string}>;select?:(filter:string)=>void}){
  const max=Math.max(1,...values.map(item=>item.total))
  const reduced=useReducedMotion()
  return <section className="card ops-panel"><header><h2>{title}</h2><p>{subtitle}</p></header>
    {!values.length||!values.some(item=>item.total>0)?<p>No records in this view.</p>:<ul className="ops-bars">{values.map(item=>{
      const bar=<><span title={item.label}>{item.label}</span><span className="ops-bar-track" aria-hidden="true"><motion.span initial={reduced?false:{width:0}}
        animate={{width:(item.total/max*100)+'%'}} transition={{duration:reduced?0:.18}} /></span><strong>{item.total}</strong></>
      return <li key={item.label}>{item.filter&&select?<button className="ops-bar-row" onClick={()=>select(item.filter!)}>{bar}</button>:<div className="ops-bar-row">{bar}</div>}</li>
    })}</ul>}
  </section>
}

function ActivityView({initial,org}:{initial:Event[];org:string}){
  const [page,setPage]=useState(-1)
  const result=useResource<Event[]>(page>=0?ROOT+'/'+org+'/activity?size=10&page='+page:null)
  const events=page<0?initial:result.data
  return <section className="card ops-panel"><header><h2>Recent compliance activity</h2><p>Recorded actions and workspace actors</p></header>
    {result.error?<Problem error={result.error} retry={result.reload} />:!events?<Loading>Loading activity…</Loading>:events.length?
      <ol className="ops-feed">{events.map(item=><li key={item.id}><div><strong>{words(item.kind)}</strong>
        <p>{item.supplierId?<Link to={'/approvals/'+org+'/'+item.supplierId}>{item.supplierName}</Link>:'Workspace'} · {item.actorId?'Actor '+item.actorId:'System'}</p></div>
        <time dateTime={item.occurredAt}>{date(item.occurredAt)}</time></li>)}</ol>:<p>No activity has been recorded.</p>}
    <div className="button-row">{page<0?<button className="button secondary" onClick={()=>setPage(0)}>View activity history</button>:<>
      <button className="button secondary" disabled={page===0} onClick={()=>setPage(page-1)}>Previous activity</button>
      <button className="button secondary" disabled={events?.length!==10} onClick={()=>setPage(page+1)}>Next activity</button></>}</div>
  </section>
}

function RecordsDialog({base,org,filter,title,days,close}:{base:string;org:string;filter:string;title:string;days:string;close:()=>void}){
  const [page,setPage]=useState(0)
  const result=useResource<RecordRow[]>(base+'/records?size=12&filter='+filter+'&days='+days+'&page='+page)
  return <Dialog title={title} close={close}>
    {result.error?<Problem error={result.error} retry={result.reload} />:!result.data?<Loading>Loading records…</Loading>:result.data.length?
      <ul className="ops-feed">{result.data.map((item,index)=><li key={item.supplierId+'-'+index}><div><Link to={item.documentId?
        '/documents/'+org+'/'+item.documentId:filter==='MISSING'?'/documents/'+org+'?supplier='+item.supplierId:'/approvals/'+org+'/'+item.supplierId}><strong>{item.name}</strong></Link>
        <p>{words(item.detail)}</p></div></li>)}</ul>:<p>No matching records.</p>}
    <div className="button-row"><button className="button secondary" disabled={page===0} onClick={()=>setPage(page-1)}>Previous</button>
      <button className="button secondary" disabled={result.data?.length!==12} onClick={()=>setPage(page+1)}>Next</button>
      <button className="button secondary" onClick={close}>Close</button></div>
  </Dialog>
}

function InboxDialog({base,org,close,changed}:{base:string;org:string;close:()=>void;changed:()=>void}){
  const [page,setPage]=useState(0)
  const result=useResource<Inbox>(base+'/notifications?size=10&page='+page)
  const emailPreference=useResource<EmailPreference>(base+'/notifications/email-preference')
  const [preview,setPreview]=useState<Notice>()
  const [error,setError]=useState<unknown>()
  const [saving,setSaving]=useState<string>()
  const [savingEmail,setSavingEmail]=useState(false)
  async function read(id:string){
    setSaving(id);setError(undefined)
    try{await api(base+'/notifications/'+id+'/read',{method:'PUT'});result.reload();changed()}
    catch(failure){setError(failure)}finally{setSaving(undefined)}
  }
  async function setEmailPreference(enabled:boolean){
    setSavingEmail(true);setError(undefined)
    try{await api(base+'/notifications/email-preference',{method:'PUT',body:JSON.stringify({enabled})});emailPreference.reload()}
    catch(failure){setError(failure)}finally{setSavingEmail(false)}
  }
  return <Dialog title="Notifications" close={close}>
    {error!==undefined&&<Problem error={error} />}
    <section className="ops-preview" aria-labelledby="email-preference-title"><h3 id="email-preference-title">Email notifications</h3>
      {!emailPreference.data?<Loading>Loading email preference…</Loading>:<>
        <label><input type="checkbox" checked={emailPreference.data.enabled} disabled={savingEmail||(!emailPreference.data.canEnable&&!emailPreference.data.enabled)}
          onChange={event=>void setEmailPreference(event.target.checked)} /> Send workspace notices to my verified account email</label>
        <p>{!emailPreference.data.canEnable?'Verify an email address with your identity provider before enabling this option.':
          emailPreference.data.deliveryEnabled?'You can turn this off at any time.':'Preference saved; no email is sent while delivery is disabled in this environment.'}</p>
      </>}
    </section>
    {preview&&<section className="ops-preview"><h3>Local email preview</h3><p>No email was sent.</p><strong>Supplyguard workspace notification</strong>
      <p>{notices[preview.kind]??words(preview.kind)}</p><button className="button secondary" onClick={()=>setPreview(undefined)}>Hide preview</button></section>}
    {result.error?<Problem error={result.error} retry={result.reload} />:!result.data?<Loading>Loading notifications…</Loading>:result.data.items.length?
    <ul className="ops-feed">{result.data.items.map(item=><li key={item.id}><div>
      <strong>{notices[item.kind]??words(item.kind)}</strong><p>{date(item.deliveredAt)} · {item.readAt?'Read':'Unread'}</p>
      <div className="button-row"><Link className="button secondary" to={'/approvals/'+org+'/'+item.supplierId}>View supplier</Link>
        {!item.readAt&&<button className="button secondary" disabled={saving===item.id} onClick={()=>void read(item.id)}>Mark as read</button>}
        <button className="button secondary" onClick={()=>setPreview(item)}>Email preview</button></div></div></li>)}</ul>:<p>No notifications yet.</p>}
    <div className="button-row"><button className="button secondary" disabled={page===0} onClick={()=>setPage(page-1)}>Previous</button>
      <button className="button secondary" disabled={result.data?.items.length!==10} onClick={()=>setPage(page+1)}>Next</button>
      <button className="button secondary" onClick={close}>Close</button></div>
  </Dialog>
}
