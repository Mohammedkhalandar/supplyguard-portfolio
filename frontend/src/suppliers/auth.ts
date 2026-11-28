import Keycloak from 'keycloak-js'

export const keycloak = new Keycloak({
  url: import.meta.env.VITE_KEYCLOAK_URL ?? 'http://localhost:8081',
  realm: 'supplyguard',
  clientId: 'supplyguard-local',
})

let initialization: Promise<boolean> | undefined

export function initializeAuth() {
  initialization ??= keycloak.init({
    onLoad: 'check-sso',
    pkceMethod: 'S256',
    responseMode: 'query',
    checkLoginIframe: false,
    messageReceiveTimeout: 5000,
  })
  return initialization
}

export function signIn() {
  return keycloak.login({ redirectUri: location.origin + location.pathname })
}

export function signOut() {
  sessionStorage.removeItem('supplyguard-invitation')
  return keycloak.logout({ redirectUri: location.origin + '/' })
}
