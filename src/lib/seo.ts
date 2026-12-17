import { LISTING_BY_CODE } from "../market/universe";
import { API_DOCS_PATH, ETF_PATH, HEATMAP_PATH, MARKET_PATH, NEWS_PATH, PRIVACY_PATH, PRIVATE_ROUTES, TALK_PATH, TAP_PATH, TERMS_PATH, type Route } from "../router";

/** 검색 결과에 남길 대표 주소. Firebase 기본 주소(web.app)로 열어도 이 도메인으로 모은다. */
export const SITE_ORIGIN = "https://syuenasset.xyz";

const HOME_TITLE = "슈엔증권";
/** 링크 미리보기에만 쓰는 홈 제목. 탭 이름은 짧게 둔다. */
const HOME_SHARE_TITLE = "슈엔증권 · 좋아하는 게임에 투자하는 모의 거래소";
const HOME_DESCRIPTION = "게임 20종이 가상 주식으로 상장된 모의투자 게임. 수습 트레이더로 입사해 승진하고, 팬덤끼리 수익률로 겨뤄 보세요. 실제 돈은 오가지 않아요.";

export function titleFor(route: Route): string {
  if (route.name === "market") {
    const name = route.ticker ? LISTING_BY_CODE[route.ticker]?.name : undefined;
    return name ? `${name} · 거래 · 슈엔증권` : "주식 · 거래 · 슈엔증권";
  }
  if (route.name === "trade") {
    const name = route.ticker ? LISTING_BY_CODE[route.ticker]?.name : undefined;
    return name ? `${name} · 거래 · 슈엔증권` : "거래 · 슈엔증권";
  }
  if (route.name === "derivatives") {
    const label = route.tab === "futures" ? "선물" : "옵션";
    return `${label} · 거래 · 슈엔증권`;
  }
  if (route.name === "etf") return `${route.ticker ? `${route.ticker} · ` : ""}ETF · 주식 · 슈엔증권`;
  if (route.name === "heatmap") return "히트맵 · 슈엔증권";
  if (route.name === "tap") return `${route.code ? `${LISTING_BY_CODE[route.code]?.name ?? route.code} · ` : ""}탭 베팅 · 슈엔증권`;
  if (route.name === "news") return "뉴스 · 슈엔증권";
  if (route.name === "ranking") return "투자 랭킹 · 슈엔증권";
  if (route.name === "talk") return `${route.code ? `${LISTING_BY_CODE[route.code]?.name ?? route.code} · ` : ""}종목토론 · 슈엔증권`;
  if (route.name === "apiDocs") return "OpenAPI · 슈엔증권";
  if (route.name === "terms") return "이용약관 · 슈엔증권";
  if (route.name === "privacy") return "개인정보처리방침 · 슈엔증권";
  if (route.name === "mypage") return "내 계좌 · 슈엔증권";
  if (route.name === "settings") return "설정 · 슈엔증권";
  if (route.name === "titles") return "칭호 설정 · 슈엔증권";
  if (route.name === "attendance") return "출석체크 · 슈엔증권";
  if (route.name === "quant") return "퀀트 전략 · 슈엔증권";
  if (route.name === "charge") return "충전하기 · 슈엔증권";
  if (route.name === "career") return "내 커리어 · 슈엔증권";
  if (route.name === "loan") return "대출 · 슈엔증권";
  if (route.name === "billboard") return "전광판 · 슈엔증권";
  if (route.name === "admin") return "관리자 · 슈엔증권";
  if (route.name === "login") return "로그인 · 슈엔증권";
  if (route.name === "notFound") return "없는 화면 · 슈엔증권";
  return HOME_TITLE;
}

/** 검색에 올릴 화면의 대표 경로. 로그인이 필요하거나 없는 화면은 null이라 색인하지 않는다. */
export function canonicalPath(route: Route): string | null {
  if (PRIVATE_ROUTES.has(route.name)) return null;
  switch (route.name) {
    case "home": return "/";
    /* 종목 상세와 거래는 같은 터미널이라 한 주소로 모은다. */
    case "market":
    case "trade":
      return route.ticker && !LISTING_BY_CODE[route.ticker] ? null : MARKET_PATH(route.ticker);
    case "etf": return route.ticker ? ETF_PATH(route.ticker) : MARKET_PATH(null);
    case "heatmap": return HEATMAP_PATH;
    case "derivatives": return `/derivatives/${route.tab}`;
    case "tap": return TAP_PATH(null);
    /* 기사마다 제목이 따로 없어 목록 한 곳으로 모은다. */
    case "news": return NEWS_PATH(null);
    case "ranking": return "/ranking";
    case "talk": return route.code && !LISTING_BY_CODE[route.code] ? null : TALK_PATH(route.code);
    case "apiDocs": return API_DOCS_PATH;
    case "terms": return TERMS_PATH;
    case "privacy": return PRIVACY_PATH;
    default: return null;
  }
}

export function descriptionFor(route: Route): string {
  if (route.name === "market" || route.name === "trade") {
    const listing = route.ticker ? LISTING_BY_CODE[route.ticker] : undefined;
    return listing
      ? `${listing.name}(${listing.publisher}) 가상 주식의 실시간 모의 시세와 차트, 호가, 관련 게임 뉴스를 확인하고 모의 자금으로 거래해 보세요. 실제 주식이 아닙니다.`
      : "니케, 원신, 블루 아카이브 등 게임 20종 가상 주식의 실시간 모의 시세와 등락률, 거래량을 한눈에 비교해 보세요.";
  }
  if (route.name === "etf") return "여러 게임주를 묶은 가상 ETF의 모의 시세와 구성 종목을 확인하고 모의 자금으로 거래해 보세요.";
  if (route.name === "heatmap") return "게임주 전체의 오르내림을 히트맵으로 한눈에 보세요. 슈엔증권의 모의 시세입니다.";
  if (route.name === "derivatives") return `게임주 지수 ${route.tab === "futures" ? "선물" : "옵션"}을 모의 자금으로 거래하며 파생상품의 움직임을 익혀 보세요. 실제 돈은 오가지 않아요.`;
  if (route.name === "tap") return "게임주 차트의 다음 움직임을 맞히는 슈엔증권 탭 베팅. 모의 자금으로만 즐기는 게임입니다.";
  if (route.name === "news") return "게임 업계 소식과 그 소식이 가상 게임주 시세에 준 영향을 함께 읽어 보세요.";
  if (route.name === "ranking") return "슈엔증권 투자자들의 수익률과 자산 순위를 확인해 보세요.";
  if (route.name === "talk") {
    const name = route.code ? LISTING_BY_CODE[route.code]?.name : undefined;
    return `${name ?? "게임주"} 투자자들이 시세와 게임 소식을 이야기하는 슈엔증권 종목토론방입니다.`;
  }
  if (route.name === "apiDocs") return "게임주 모의 시세 조회와 모의 주문을 프로그램으로 할 수 있는 슈엔증권 OpenAPI 안내입니다.";
  if (route.name === "terms") return "슈엔증권 서비스 이용약관입니다.";
  if (route.name === "privacy") return "슈엔증권 개인정보처리방침입니다.";
  return HOME_DESCRIPTION;
}

function setMeta(key: "name" | "property", value: string, content: string): void {
  let tag = document.head.querySelector<HTMLMetaElement>(`meta[${key}="${value}"]`);
  if (!tag) {
    tag = document.createElement("meta");
    tag.setAttribute(key, value);
    document.head.append(tag);
  }
  tag.content = content;
}

/**
 * 화면마다 제목·설명·대표 주소를 바꾼다. index.html 하나가 모든 주소에 쓰이므로 canonical을 거기에 적으면
 * 모든 화면이 홈의 복제본으로 처리된다. 그래서 화면이 정해진 뒤 여기서만 넣는다.
 */
export function applySeo(route: Route): void {
  const title = titleFor(route);
  const shareTitle = route.name === "home" ? HOME_SHARE_TITLE : title;
  const description = descriptionFor(route);
  const path = canonicalPath(route);
  document.title = title;
  setMeta("name", "description", description);
  setMeta("property", "og:title", shareTitle);
  setMeta("property", "og:description", description);
  setMeta("name", "twitter:title", shareTitle);
  setMeta("name", "robots", path === null ? "noindex" : "index, follow, max-image-preview:large");

  let link = document.head.querySelector<HTMLLinkElement>('link[rel="canonical"]');
  if (path === null) {
    link?.remove();
    return;
  }
  if (!link) {
    link = document.createElement("link");
    link.rel = "canonical";
    document.head.append(link);
  }
  link.href = SITE_ORIGIN + path;
  setMeta("property", "og:url", SITE_ORIGIN + path);
}
