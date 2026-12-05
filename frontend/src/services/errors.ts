import type { Problem } from '@/types/api'

export class ApiError extends Error {
  readonly problem: Problem
  constructor(problem: Problem) {
    super(problem.detail ?? problem.title)
    this.name = 'ApiError'
    this.problem = problem
  }
  get status() { return this.problem.status }
  fieldError(field: string) { return this.problem.errors?.find((e) => e.field === field)?.message }
}

export function problem(status: number, title: string, detail?: string, errors?: Problem['errors']): ApiError {
  return new ApiError({ type: 'about:blank', title, status, detail, errors })
}

export function errorMessage(e: unknown): string {
  if (e instanceof ApiError) return e.problem.detail ?? e.problem.title
  if (e instanceof Error) return e.message
  return 'Unexpected error'
}
