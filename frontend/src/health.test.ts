import { describe, expect, it, vi } from 'vitest'
import { readHealth } from './health'

describe('readHealth', () => {
  it.each([
    [200, '{"status":"UP"}', 'operational'],
    [503, '{"status":"DOWN"}', 'degraded'],
    [503, '{"status":"UP"}', 'degraded'],
    [502, '{"status":"UP"}', 'unreachable'],
    [200, '{"status":3}', 'unreachable'],
    [200, '<html></html>', 'unreachable'],
  ])('maps HTTP %s with body %s to %s', async (status, body, expected) => {
    const fetchHealth = vi.fn<typeof fetch>().mockResolvedValue(new Response(body, { status }))
    expect(await readHealth(new AbortController().signal, fetchHealth)).toBe(expected)
  })

  it('handles a transport failure', async () => {
    const fetchHealth = vi.fn<typeof fetch>().mockRejectedValue(new TypeError('Network error'))
    expect(await readHealth(new AbortController().signal, fetchHealth)).toBe('unreachable')
  })
})
