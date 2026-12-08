import type { Career, CareerStep } from "../../lib/career";
import type { Route } from "../../router";

/*
 * 수습 OJT를 순서대로 따라가는 길. 서버가 주는 단계 순서(주력 게임 → 종목 화면 → 지정가 매수 → 매도 → 리스크 교육)
 * 그대로 한 번에 한 단계만 안내하고, 각 단계는 그 일을 하는 화면으로 바로 보낸다.
 */

export type OjtPlace = { to: string; place: string };

/** 아직 안 끝낸 첫 단계. 이 단계가 끝나야 다음 단계를 안내한다. */
export function currentOjtStep(career: Career | null): CareerStep | undefined {
  if (!career || career.legacy || career.exempt || career.grade !== "TRAINEE") return undefined;
  return career.promotion.find((step) => !step.done);
}

/** 앞 단계를 다 끝냈는지. 순서를 건너뛰어 다음 단계를 먼저 하지 않게 막을 때 쓴다. */
export function ojtReached(career: Career | null, stepId: string): boolean {
  const current = currentOjtStep(career);
  if (!current || !career) return false;
  const order = career.promotion.map((step) => step.id);
  return order.indexOf(stepId) <= order.indexOf(current.id);
}

/** 단계를 하러 가는 화면. 종목 화면·주문은 고른 주력 게임 종목으로 바로 연다. */
export function ojtPlace(stepId: string, fandomCode: string | null): OjtPlace {
  const trade = fandomCode ? `/trade/${fandomCode}` : "/market";
  switch (stepId) {
    case "FANDOM": return { to: "/career#nx-fandom-title", place: "주력 게임 고르기" };
    case "MARKET": return { to: trade, place: "종목 화면" };
    case "LIMIT_BUY": return { to: trade, place: "주문 화면" };
    case "SELL": return { to: trade, place: "주문 화면" };
    case "RISK": return { to: "/career#nx-ojt-risk", place: "리스크 교육" };
    default: return { to: "/career", place: "내 커리어" };
  }
}

/** 지금 그 단계를 하는 화면에 와 있는지. 와 있으면 "이어서" 대신 여기서 할 일을 말한다. */
export function onOjtPlace(stepId: string, route: Route): boolean {
  switch (stepId) {
    case "FANDOM":
    case "RISK":
      return route.name === "career";
    case "MARKET":
      return route.name === "market" || route.name === "trade";
    case "LIMIT_BUY":
    case "SELL":
      return (route.name === "trade" || route.name === "market") && route.ticker !== null;
    default:
      return false;
  }
}

/** 해시까지 붙은 주소로 가면 그 자리로 스크롤한다. 화면이 그려진 뒤에 찾도록 잠깐 기다린다. */
export function scrollToHash(to: string): void {
  const hash = to.split("#")[1];
  if (!hash) return;
  let tries = 0;
  const timer = window.setInterval(() => {
    const target = document.getElementById(hash);
    tries += 1;
    if (!target && tries < 20) return;
    window.clearInterval(timer);
    target?.scrollIntoView({ behavior: "smooth", block: "start" });
  }, 120);
}

/**
 * 화면을 막는 모달 창(공지·로그인·발령장 등)이 떠 있는지. 주문창처럼 화면 안에 열어 둔 dialog는 치지 않는다.
 * :modal을 모르는 브라우저에서는 열린 dialog가 있으면 모달로 본다.
 */
export function modalOpen(): boolean {
  try {
    return document.querySelector("dialog:modal") !== null;
  } catch {
    return document.querySelector("dialog[open]") !== null;
  }
}
