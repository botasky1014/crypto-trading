import type { ClassValue } from 'clsx'
import { clsx } from 'clsx'
import { twMerge } from 'tailwind-merge'

/** Joins class names and resolves conflicting Tailwind classes (shadcn-vue convention). */
export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs))
}
