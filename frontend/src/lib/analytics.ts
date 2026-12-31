// 공개 측정 ID(G-XXXXXXXXXX). 빌드 시점에 주입되며 비어 있으면 분석 코드는 렌더링되지 않는다.
const GA_ID_PATTERN = /^G-[A-Z0-9]{4,20}$/;

const rawId = process.env.NEXT_PUBLIC_GA_MEASUREMENT_ID?.trim() ?? "";

export const GA_MEASUREMENT_ID = GA_ID_PATTERN.test(rawId) ? rawId : null;

declare global {
  interface Window {
    gtag?: (...args: unknown[]) => void;
  }
}

// 개인정보(이름, 연락처, 문의 내용)는 이벤트 파라미터에 넣지 않는다.
export function trackEvent(name: string, params?: Record<string, string | number>): void {
  if (!GA_MEASUREMENT_ID || typeof window === "undefined" || typeof window.gtag !== "function") return;
  window.gtag("event", name, params);
}
