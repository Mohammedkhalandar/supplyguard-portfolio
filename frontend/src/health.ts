export type Health = 'checking' | 'operational' | 'degraded' | 'unreachable'

export async function readHealth(signal: AbortSignal, request = fetch): Promise<Health> {
  try {
    const response = await request('/actuator/health', { signal, cache: 'no-store' })
    if (!response.ok && response.status !== 503) return 'unreachable'
    const result: unknown = await response.json()
    if (!result || typeof result !== 'object' || !('status' in result)) return 'unreachable'
    if (typeof result.status !== 'string') return 'unreachable'
    return response.ok && result.status === 'UP' ? 'operational' : 'degraded'
  } catch {
    return 'unreachable'
  }
}
