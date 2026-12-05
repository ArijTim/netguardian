import { cva, type VariantProps } from 'class-variance-authority'
import type { ComponentProps } from 'react'
import { cn } from '@/lib/utils'

export const badgeVariants = cva('inline-flex items-center gap-1.5 rounded px-1.5 py-0.5 text-[11px] font-medium leading-4 whitespace-nowrap border', {
  variants: {
    variant: {
      default: 'bg-accent text-accent-foreground border-transparent',
      outline: 'border-border text-muted-foreground bg-transparent',
      up: 'bg-up/10 text-[#047857] dark:text-[#34d399] border-up/20',
      warn: 'bg-warn/10 text-[#b45309] dark:text-[#fbbf24] border-warn/25',
      crit: 'bg-crit/10 text-[#b91c1c] dark:text-[#f87171] border-crit/25',
      high: 'bg-high/10 text-[#c2410c] dark:text-[#fb923c] border-high/25',
      unknown: 'bg-unknown/10 text-muted-foreground border-unknown/25',
      info: 'bg-primary/10 text-[#1d4ed8] dark:text-[#93c5fd] border-primary/20',
    },
  },
  defaultVariants: { variant: 'default' },
})

export function Badge({ className, variant, ...props }: ComponentProps<'span'> & VariantProps<typeof badgeVariants>) {
  return <span className={cn(badgeVariants({ variant }), className)} {...props} />
}
