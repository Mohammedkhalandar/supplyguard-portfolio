import { useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ArrowRight, Building2, Plus, Search } from 'lucide-react'
import { suppliersApi, type SupplierPage, type Workspace } from './api'
import { Loading, Problem, StatusPill } from './ui'
import { useResource } from './useResource'

const PAGE_SIZE = 10
const displayNumber = new Intl.NumberFormat()

export function SupplierDirectory({ workspace }: { workspace: Workspace }) {
  const [params, setParams] = useSearchParams()
  const search = params.get('search') ?? ''
  const [query, setQuery] = useState(search)
  useEffect(() => { setQuery(search) }, [search])
  const page = Math.max(0, Number.parseInt(params.get('page') ?? '0', 10) || 0)
  const status = params.get('status') ?? ''
  const sort = params.get('sort') ?? 'NAME'
  const request = new URLSearchParams({ page: String(page), size: String(PAGE_SIZE), search, sort })
  if (status) request.set('status', status)
  const { data, error, reload } = useResource<SupplierPage>(suppliersApi(workspace.id) + '?' + request)
  const change = (name: string, value: string) => {
    const next = new URLSearchParams(params)
    if (value) next.set(name, value)
    else next.delete(name)
    if (name !== 'page') next.delete('page')
    setParams(next)
  }
  const showAdd = workspace.canManageSuppliers
  return <section className="supplier-page" aria-labelledby="supplier-title">
    <header className="supplier-page-heading">
      <div><h1 id="supplier-title">Supplier directory</h1><p>Manage supplier profiles and onboarding for {workspace.name}.</p></div>
      {showAdd && <Link className="button" to="new"><Plus size={17} aria-hidden="true" /> Add supplier</Link>}
    </header>
    <div className="card directory">
      <form className="directory-controls" onSubmit={event => { event.preventDefault(); change('search', query.trim()) }}>
        <label className="directory-search">Search suppliers
          <span><input type="search" aria-label="Search suppliers" maxLength={160} placeholder="Name or email" value={query} onChange={event => setQuery(event.target.value)} />
            <button type="submit" className="button secondary"><Search size={17} aria-hidden="true" /> Search</button></span>
        </label>
        <label>Status<select aria-label="Status" value={status} onChange={event => change('status', event.target.value)}>
          <option value="">All statuses</option><option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option>
        </select></label>
        <label>Sort by<select aria-label="Sort by" value={sort} onChange={event => change('sort', event.target.value)}>
          <option value="NAME">Name (A–Z)</option><option value="UPDATED">Recently updated</option>
        </select></label>
      </form>
      <div aria-busy={!data && !error}>
        {error !== undefined ? <div className="directory-empty"><Problem error={error} retry={reload} /></div>
          : !data ? <Loading>Loading suppliers…</Loading>
          : !data.items.length ? <div className="directory-empty">
            <span className="tile"><Building2 size={20} aria-hidden="true" /></span>
            <h2>{search || status || page ? 'No matching suppliers' : 'No suppliers yet'}</h2>
            <p>{search || status || page ? 'Change your search or filters to see more results.' : 'Supplier profiles will appear here after registration.'}</p>
            {(search || status || page) && <button className="button secondary" onClick={() => { setParams({}); setQuery('') }}>Clear filters</button>}
          </div> : <>
            <table className="supplier-table">
              <caption className="sr-only">Suppliers in {workspace.name}</caption>
              <thead><tr><th scope="col">Supplier</th><th scope="col">Country</th><th scope="col">Status</th><th scope="col">Profile</th></tr></thead>
              <tbody>{data.items.map(supplier => <tr key={supplier.id}>
                <th scope="row"><Link to={supplier.id}>{supplier.name}</Link><span>{supplier.contactEmail}</span></th>
                <td>{supplier.country}</td><td><StatusPill status={supplier.status} /></td>
                <td><Link className="icon-button" to={supplier.id} aria-label={'View ' + supplier.name}><ArrowRight size={16} aria-hidden="true" /></Link></td>
              </tr>)}</tbody>
            </table>
            <ul className="supplier-mobile-list">{data.items.map(supplier => <li key={supplier.id}>
              <Link to={supplier.id}><strong>{supplier.name}</strong><span>{supplier.contactEmail}</span><span>{supplier.country} <StatusPill status={supplier.status} /></span></Link>
            </li>)}</ul>
            <div className="directory-pagination">
              <p role="status">{displayNumber.format(page * PAGE_SIZE + 1)}–{displayNumber.format(page * PAGE_SIZE + data.items.length)} of {displayNumber.format(data.total)}</p>
              <div className="button-row"><button className="button secondary" disabled={page === 0} onClick={() => change('page', String(page - 1))}>Previous</button>
                <button className="button secondary" disabled={(page + 1) * PAGE_SIZE >= data.total} onClick={() => change('page', String(page + 1))}>Next</button></div>
            </div>
          </>}
      </div>
    </div>
  </section>
}
