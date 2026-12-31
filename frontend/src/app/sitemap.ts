import { MetadataRoute } from "next";
import { getSitemapData } from "@/lib/api/public-meta";
import { getSiteUrl } from "@/lib/site-url";

// API 설정과 연결 상태는 빌드 시 빈 sitemap으로 숨기지 않고 요청 시 검증한다.
export const dynamic = "force-dynamic";

// lastModified는 실제 변경일을 알 수 있을 때만 넣는다. 요청 시각을 넣으면 검색엔진이 신호를 신뢰하지 않게 된다.
export default async function sitemap(): Promise<MetadataRoute.Sitemap> {
  const siteUrl = getSiteUrl();
  const { products, categories } = await getSitemapData();

  const productTimes = products.map((product) => new Date(product.updatedAt)).filter((date) => !Number.isNaN(date.getTime()));
  const latestProductUpdate = productTimes.length > 0 ? new Date(Math.max(...productTimes.map((date) => date.getTime()))) : undefined;

  const staticPages: Array<{ route: string; lastModified?: Date; changeFrequency: "weekly" | "monthly"; priority: number }> = [
    { route: "/", lastModified: latestProductUpdate, changeFrequency: "weekly", priority: 1 },
    { route: "/products", lastModified: latestProductUpdate, changeFrequency: "weekly", priority: 0.9 },
    { route: "/about", changeFrequency: "monthly", priority: 0.6 },
    { route: "/contact", changeFrequency: "monthly", priority: 0.6 },
    { route: "/privacy", changeFrequency: "monthly", priority: 0.6 },
  ];
  const staticRoutes: MetadataRoute.Sitemap = staticPages.map(({ route, ...entry }) => ({ url: `${siteUrl}${route}`, ...entry }));

  const productRoutes: MetadataRoute.Sitemap = products.map((product) => {
    const updatedAt = new Date(product.updatedAt);
    return {
      url: `${siteUrl}/products/${product.id}`,
      ...(Number.isNaN(updatedAt.getTime()) ? {} : { lastModified: updatedAt }),
      changeFrequency: "weekly",
      priority: 0.8,
    };
  });

  const categoryRoutes: MetadataRoute.Sitemap = categories.map((category) => ({
    url: `${siteUrl}/products/category/${category.id}`,
    changeFrequency: "weekly",
    priority: 0.7,
  }));

  return [...staticRoutes, ...productRoutes, ...categoryRoutes];
}
