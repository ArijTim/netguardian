import { BrickWall, Cpu, HardDrive, Monitor, Router, Server, Wifi, type LucideIcon } from 'lucide-react'
import { cn } from '@/lib/utils'
import type { DeviceType } from '@/types/api'

export const DEVICE_ICON: Record<DeviceType, LucideIcon> = {
  ROUTER: Router,
  SWITCH: HardDrive,
  FIREWALL: BrickWall,
  SERVER: Server,
  ACCESS_POINT: Wifi,
  LINUX_HOST: Monitor,
  VIRTUAL_MACHINE: Cpu,
}

export function DeviceTypeIcon({ type, className }: { type: DeviceType; className?: string }) {
  const Icon = DEVICE_ICON[type]
  return <Icon className={cn('size-4 text-muted-foreground', className)} strokeWidth={1.8} aria-hidden />
}
