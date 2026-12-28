import { registerDecorator, ValidationOptions } from 'class-validator';

/**
 * Privacy guard for free text (descriptions, notes, comments): rejects runs
 * of 9 or more digits, which is what UTRs (12 digits) and bank account
 * numbers (9 to 18 digits) look like. Separators like spaces or dashes
 * between digits are ignored, so "1234 5678 9012" is rejected too.
 * Shared records must never carry the owner's transaction references.
 */
export const LONG_DIGIT_RUN = /\d(?:[\s-]?\d){8,}/;

export function containsLongDigitRun(s: string): boolean {
  return LONG_DIGIT_RUN.test(s);
}

export function NoLongDigitRuns(options?: ValidationOptions): PropertyDecorator {
  return (object: object, propertyName: string | symbol) => {
    registerDecorator({
      name: 'noLongDigitRuns',
      target: object.constructor,
      propertyName: propertyName as string,
      options: {
        message: `${String(propertyName)} must not contain long digit sequences (UTRs or account numbers are never shared)`,
        ...options,
      },
      validator: {
        validate: (value: unknown) => typeof value !== 'string' || !containsLongDigitRun(value),
      },
    });
  };
}
