import { describe, expect, it } from 'vitest'

import { fakeAccessToken } from '@/test/auth'

import { realmRoles } from './jwt'

describe('realmRoles', () => {
  it('reads realm_access.roles of the access token', () => {
    expect(realmRoles(fakeAccessToken(['user', 'admin']))).toEqual(['user', 'admin'])
  })

  it('is empty for a token without roles or not a JWT', () => {
    expect(realmRoles(fakeAccessToken([]))).toEqual([])
    expect(realmRoles('test-token')).toEqual([])
    expect(realmRoles('a.%%%.c')).toEqual([])
    expect(realmRoles(null)).toEqual([])
  })
})
