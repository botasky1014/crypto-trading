import { useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { account } from '@/shared/api/types'

// Types generated from account's OpenAPI document (`pnpm gen:api`).
type Schemas = account.components['schemas']

export type ConfigSummary = Schemas['ConfigSummary']
export type Config = Schemas['ConfigResponse']
export type UpdateConfigRequest = Schemas['UpdateConfigRequest']

const CONFIGS_KEY = ['admin', 'configs'] as const

/** The business configs the admin API manages (Nacos Data IDs, P6-T05). */
export function useConfigList() {
  return useQuery({
    queryKey: CONFIGS_KEY,
    queryFn: ({ signal }) => request<ConfigSummary[]>('/api/admin/configs', { signal }),
  })
}

/** One config with its md5 (sent back on save: Nacos compares it, 409 CONFIG_CHANGED otherwise). */
export function useConfig(dataId: MaybeRefOrGetter<string | null>) {
  return useQuery({
    queryKey: [...CONFIGS_KEY, () => toValue(dataId)],
    queryFn: ({ signal }) =>
      request<Config>(`/api/admin/configs/${encodeURIComponent(toValue(dataId)!)}`, { signal }),
    enabled: () => toValue(dataId) !== null,
    // The editor starts from what was read; no refetch behind the admin's back.
    staleTime: Infinity,
    refetchOnWindowFocus: false,
  })
}

/** Saves a config (`PUT`, reason required, audited as CONFIG_UPDATE). */
export function useUpdateConfig() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ dataId, ...body }: UpdateConfigRequest & { dataId: string }) =>
      request<Config>(`/api/admin/configs/${encodeURIComponent(dataId)}`, {
        method: 'PUT',
        body,
      }),
    onSuccess: (config) => {
      queryClient.setQueryData([...CONFIGS_KEY, config.dataId], config)
      void queryClient.invalidateQueries({ queryKey: CONFIGS_KEY, exact: true })
    },
  })
}
