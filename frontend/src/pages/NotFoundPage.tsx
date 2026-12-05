import { Compass } from 'lucide-react'
import { Link } from 'react-router'
import { Button } from '@/components/ui/button'
import { EmptyState } from '@/components/common/states'

export default function NotFoundPage() {
  return (
    <EmptyState icon={Compass} title="Page not found" description="This address does not match any NetGuardian screen."
      action={<Button asChild variant="outline"><Link to="/">Back to overview</Link></Button>} className="py-24" />
  )
}
