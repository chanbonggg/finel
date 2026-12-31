import { notFound } from 'next/navigation';

// Render the standard 404 inside the admin layout, without public scripts.
export default function AdminMissingPage() {
  notFound();
}
