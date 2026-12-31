'use client';

import { useSelectedLayoutSegment } from 'next/navigation';
import GoogleAnalytics from '@/components/GoogleAnalytics';
import { safeJsonLd } from '@/lib/metadata-utils';
import { SEO } from '@/constants/seo';
import { adminSegment } from '@/lib/admin-routes';

// Public links would prefetch routes that are unavailable on the admin host.
export default function PublicOnly({ children }: { children: React.ReactNode }) {
  return useSelectedLayoutSegment() === adminSegment ? null : children;
}

export function PublicScripts({ siteUrl }: { siteUrl: string }) {
  if (useSelectedLayoutSegment() === adminSegment) return null;

  const siteJsonLd = {
    "@context": "https://schema.org",
    "@graph": [
      {
        "@type": "Organization",
        "@id": `${siteUrl}/#organization`,
        name: SEO.siteName,
        alternateName: [SEO.siteNameKo, "finel"],
        description: SEO.companyName,
        url: siteUrl,
        logo: `${siteUrl}/og-image.png`,
        contactPoint: {
          "@type": "ContactPoint",
          telephone: "+82-2-2693-3569",
          contactType: "sales",
          areaServed: "KR",
          availableLanguage: ["ko"],
        },
      },
      {
        "@type": "WebSite",
        "@id": `${siteUrl}/#website`,
        name: SEO.siteName,
        alternateName: SEO.siteNameKo,
        url: siteUrl,
        inLanguage: "ko-KR",
        publisher: {
          "@id": `${siteUrl}/#organization`,
        },
      },
    ],
  };

  return (
    <>
      <script type="application/ld+json" dangerouslySetInnerHTML={{ __html: safeJsonLd(siteJsonLd) }} />
      <GoogleAnalytics />
    </>
  );
}
