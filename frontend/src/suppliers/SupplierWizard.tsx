import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router'
import { ArrowLeft } from 'lucide-react'
import { api, suppliersApi, type Draft, type Supplier, type Workspace } from './api'
import { Problem, SupplierFields } from './ui'

const steps = ['Business details', 'Primary contact', 'Review'] as const

export function SupplierWizard({ workspace }: { workspace: Workspace }) {
  const [draft, setDraft] = useState<Draft>({ name: '', contactEmail: '', country: '' })
  const [step, setStep] = useState(0)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>()
  const heading = useRef<HTMLHeadingElement>(null)
  const navigate = useNavigate()
  useEffect(() => { heading.current?.focus() }, [step])
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setError(undefined)
    if (step < steps.length - 1) { setStep(step + 1); return }
    setPending(true)
    try {
      const created = await api<Supplier>(suppliersApi(workspace.id), { method: 'POST', body: JSON.stringify(draft) })
      void navigate('/suppliers/' + workspace.id + '/' + created.id, { state: { created: true } })
    } catch (failure) { setError(failure) } finally { setPending(false) }
  }
  return <section className="supplier-page">
    <Link className="back-link" to={'/suppliers/' + workspace.id}><ArrowLeft size={17} aria-hidden="true" /> Supplier directory</Link>
    <header className="supplier-page-heading"><div><h1>Add supplier</h1><p>Register a supplier in {workspace.name}.</p></div></header>
    <ol className="wizard-steps" aria-label="Onboarding progress">{steps.map((label, index) =>
      <li key={label} aria-current={index === step ? 'step' : undefined} className={index <= step ? 'current' : ''}>
        <span aria-hidden="true">{index + 1}</span>{label}
      </li>)}</ol>
    <form className="card supplier-form" onSubmit={event => void submit(event)}>
      <div className="wizard-stage" key={step}>
        <h2 ref={heading} tabIndex={-1}>{steps[step]}</h2>
        {step === 0 && <SupplierFields draft={draft} change={setDraft} fields={['name', 'country']} />}
        {step === 1 && <SupplierFields draft={draft} change={setDraft} fields={['contactEmail']} />}
        {step === 2 && <dl className="supplier-facts">
          <div><dt>Supplier name</dt><dd>{draft.name}</dd></div><div><dt>Country</dt><dd>{draft.country}</dd></div>
          <div><dt>Contact email</dt><dd>{draft.contactEmail}</dd></div>
        </dl>}
        {error !== undefined && <Problem error={error} />}
      </div>
      <div className="button-row">
        {step > 0 && <button type="button" className="button secondary" disabled={pending} onClick={() => { setError(undefined); setStep(step - 1) }}>Back</button>}
        <button className="button" type="submit" disabled={pending}>{pending ? 'Saving…' : step === 2 ? 'Create supplier' : 'Continue'}</button>
      </div>
    </form>
  </section>
}
