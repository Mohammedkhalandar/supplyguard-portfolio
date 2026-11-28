// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { App } from './App'

vi.mock('./health', () => ({ readHealth: vi.fn().mockResolvedValue('operational') }))

beforeEach(() => {
  vi.stubGlobal('matchMedia', vi.fn().mockReturnValue({ matches: false }))
  vi.stubGlobal('scrollTo', vi.fn())
  localStorage.removeItem('supplyguard-theme')
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  localStorage.removeItem('supplyguard-theme')
})

const renderAt = (path: string) => render(<MemoryRouter initialEntries={[path]}><App /></MemoryRouter>)

describe('application shell keyboard and navigation semantics', () => {
  it('provides a keyboard skip destination and labeled workspace navigation', () => {
    renderAt('/')
    expect(screen.getByRole('link', { name: 'Skip to content' }).getAttribute('href')).toBe('#main')
    const main = screen.getByRole('main')
    expect(main.id).toBe('main')
    expect(main.getAttribute('tabindex')).toBe('-1')
    const nav = screen.getByRole('navigation', { name: 'Workspace' })
    expect(within(nav).getByRole('link', { name: 'Command Center' }).getAttribute('href')).toBe('/operations')
    expect(within(nav).getByRole('link', { name: 'Suppliers' }).getAttribute('href')).toBe('/suppliers')
    expect(within(nav).getByRole('link', { name: 'Documents' }).getAttribute('href')).toBe('/documents')
    expect(within(nav).getByRole('link', { name: 'Approvals' }).getAttribute('href')).toBe('/approvals')
  })

  it('moves focus to the main landmark and updates the document title after client-side navigation', async () => {
    renderAt('/unknown-page')
    expect(screen.getByRole('heading', { name: 'Page not found' })).toBeTruthy()
    fireEvent.click(screen.getByRole('link', { name: 'Return to Command Center' }))
    await waitFor(() => {
      expect(screen.getByRole('main')).toBe(document.activeElement)
      expect(document.title).toBe('Command Center | Supplyguard')
      expect(screen.getByRole('heading', { name: 'Compliance Command Center' })).toBeTruthy()
    })
    expect(window.scrollTo).toHaveBeenCalledWith(0, 0)
  })

  it('exposes the next theme action with an accessible button name', () => {
    renderAt('/')
    const dark = screen.getByRole('button', { name: 'Switch to dark theme' })
    fireEvent.click(dark)
    expect(screen.getByRole('button', { name: 'Switch to light theme' })).toBeTruthy()
    expect(document.documentElement.dataset.theme).toBe('dark')
  })
})
