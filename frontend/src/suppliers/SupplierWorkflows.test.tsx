// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router'
import { api } from './api'
import { SupplierDirectory } from './SupplierDirectory'
import { SupplierWizard } from './SupplierWizard'

vi.mock('./api',async load=>{
  const original=await load<typeof import('./api')>()
  return {...original,api:vi.fn()}
})
const request=vi.mocked(api)
const workspace={id:'workspace-test',name:'Procurement',role:'PROCUREMENT',canManageSuppliers:true}
beforeEach(()=>request.mockReset())
afterEach(cleanup)

it('combines directory search and status filters and renders the resulting empty state',async()=>{
  request.mockResolvedValue({page:0,size:10,total:0,items:[]})
  render(<MemoryRouter><SupplierDirectory workspace={workspace} /></MemoryRouter>)
  await screen.findByText('No suppliers yet')
  fireEvent.change(screen.getByRole('searchbox',{name:'Search suppliers'}),{target:{value:'  Harbor  '}})
  fireEvent.click(screen.getByRole('button',{name:/^Search$/}))
  await screen.findByText('No matching suppliers')
  fireEvent.change(screen.getByRole('combobox',{name:'Status'}),{target:{value:'INACTIVE'}})
  await waitFor(()=>expect(request.mock.calls.at(-1)?.[0]).toContain('search=Harbor&sort=NAME&status=INACTIVE'))
  fireEvent.click(await screen.findByRole('button',{name:'Clear filters'}))
  expect(await screen.findByText('No suppliers yet')).toBeTruthy()
})

it('keeps invalid input on the current onboarding step and posts only the reviewed supplier',async()=>{
  request.mockResolvedValue({id:'supplier-1'})
  render(<MemoryRouter><Routes><Route path="/" element={<SupplierWizard workspace={workspace} />}/>
    <Route path="/suppliers/workspace-test/supplier-1" element={<h1>Supplier profile</h1>} /></Routes></MemoryRouter>)
  fireEvent.click(screen.getByRole('button',{name:'Continue'}))
  expect(screen.getByRole('heading',{name:'Business details'})).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Supplier name'),{target:{value:'Harbor Components'}})
  fireEvent.change(screen.getByLabelText(/Country code/),{target:{value:'gb'}})
  fireEvent.click(screen.getByRole('button',{name:'Continue'}))
  expect(screen.getByRole('heading',{name:'Primary contact'})).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Contact email'),{target:{value:'invalid-address'}})
  fireEvent.click(screen.getByRole('button',{name:'Continue'}))
  expect(screen.getByRole('heading',{name:'Primary contact'})).toBeTruthy()
  fireEvent.change(screen.getByLabelText('Contact email'),{target:{value:'qa@example.test'}})
  fireEvent.click(screen.getByRole('button',{name:'Continue'}))
  expect(screen.getByRole('heading',{name:'Review'})).toBeTruthy()
  expect(request).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button',{name:'Create supplier'}))
  expect(await screen.findByRole('heading',{name:'Supplier profile'})).toBeTruthy()
  expect(request).toHaveBeenCalledWith('/organizations/workspace-test/suppliers',{
    method:'POST',body:JSON.stringify({name:'Harbor Components',contactEmail:'qa@example.test',country:'GB'}),
  })
})
