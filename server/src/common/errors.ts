import { HttpException, HttpStatus } from '@nestjs/common';

/**
 * Application error with a stable machine-readable code. Response body:
 * { statusCode, code, message, details? }.
 */
export class AppError extends HttpException {
  constructor(
    status: HttpStatus,
    readonly code: string,
    message: string,
    readonly details?: Record<string, unknown>,
  ) {
    super({ statusCode: status, code, message, ...(details ? { details } : {}) }, status);
  }
}

export const notFound = (what: string) => new AppError(HttpStatus.NOT_FOUND, 'not_found', `${what} not found`);
export const forbidden = (message: string) => new AppError(HttpStatus.FORBIDDEN, 'forbidden', message);
export const conflict = (code: string, message: string, details?: Record<string, unknown>) =>
  new AppError(HttpStatus.CONFLICT, code, message, details);
export const unprocessable = (code: string, message: string, details?: Record<string, unknown>) =>
  new AppError(HttpStatus.UNPROCESSABLE_ENTITY, code, message, details);
export const unauthorized = (message = 'authentication required') =>
  new AppError(HttpStatus.UNAUTHORIZED, 'unauthorized', message);
export const badRequest = (code: string, message: string) => new AppError(HttpStatus.BAD_REQUEST, code, message);

/** Thrown when an update carries a stale version. */
export const versionConflict = (entity: string, currentVersion: number, current?: unknown) =>
  conflict('version_conflict', `${entity} was changed by someone else; reload and retry`, {
    currentVersion,
    ...(current !== undefined ? { current } : {}),
  });

/** Thrown when a client-generated id is reused with a different payload. */
export const idempotencyConflict = (entity: string) =>
  conflict('idempotency_conflict', `${entity} id already used for a different request`);
