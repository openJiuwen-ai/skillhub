// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import type { TFunction } from 'i18next'
import { AuditApiError } from '@/api/audit'

/** Translate known enum labels while preserving values introduced by newer backends. */
export function auditLabel(
  t: TFunction,
  group: 'actions' | 'results' | 'sources' | 'eventTypes' | 'objectTypes',
  value: string,
): string {
  return t(`audit.${group}.${value}`, { defaultValue: value })
}

/** Resolve local fallback errors at render time so an open error follows language changes. */
export function auditErrorMessage(error: unknown, t: TFunction, fallback: 'load' | 'export'): string {
  if (error instanceof AuditApiError && error.translationKey) {
    return t(error.translationKey, { status: error.status })
  }
  // Server-provided messages and historical data retain their original contents.
  if (error instanceof Error && error.message) return error.message
  return t(`audit.errors.${fallback}`)
}
