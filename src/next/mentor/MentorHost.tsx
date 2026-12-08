import { useEffect, useState } from "react";
import { signOut } from "firebase/auth";
import { authErrorMessage, guestModeAvailable, isGuest, openLoginPrompt, startGuestSession, useAuthUser, useLoginPrompt } from "../../lib/auth";
import { firebaseAuth } from "../../lib/firebase";
import { useCareer, type Career, type CareerEvent } from "../../lib/career";
import { reloadProfile, useProfile } from "../../lib/profile";
import { useEngagement } from "../../lib/engagement";
import { navigate, useRoute } from "../../router";
import { Link } from "../../components/Link";
import { MentorDialog, type Certificate, type MentorTone } from "./MentorDialog";
import { DESK_OPENED, fill, introSpeech, OJT_DONE, OJT_HERE, OJT_HINT, promotionLine, scoldLines, TRIAL_GATE_SPEECH, WELCOME_SPEECH } from "./lines";
import { MentorPortrait, useTypewriter } from "./MentorPortrait";
import { markWelcomed, readMentor, shouldWelcome, writeMentor } from "./mentorStore";
import { currentOjtStep, onOjtPlace, ojtPlace, scrollToHash } from "./ojtTour";

type Scene = { tone: MentorTone; title: string; pages: string[]; certificate?: Certificate; primary?: { label: string; to?: string } };

/** 로그인 전 첫 인사를 띄우지 않는 화면. 약관을 읽거나 로그인하러 온 사람은 붙잡지 않는다. */
const NO_WELCOME = new Set(["login", "terms", "privacy", "apiDocs", "admin"]);
/** 첫 방문 인사에서 바로 체험을 시작했는지. 그랬으면 첫 출근 대사를 또 하지 않는다. */
let joinedFromWelcome = false;

const GRADE_LABEL: Record<string, string> = {
  TRAINEE: "수습", STAFF: "사원", ASSOCIATE: "대리", MANAGER: "과장", SENIOR_MANAGER: "차장", GENERAL_MANAGER: "부장", EXECUTIVE: "이사",
};
const ALLOCATION: Record<string, number> = {
  STAFF: 3_000_000, ASSOCIATE: 10_000_000, MANAGER: 30_000_000, SENIOR_MANAGER: 100_000_000, GENERAL_MANAGER: 300_000_000, EXECUTIVE: 1_000_000_000,
};
/** 한 번에 하나만 말한다. 승진이 강등보다, 강등이 재교육·일일 한도보다 먼저다. */
const PRIORITY: Record<string, number> = { PROMOTE: 4, DEMOTE: 3, RETRAIN: 2, DAY_LIMIT: 1 };
const kstDate = (iso: string) => new Date(iso).toLocaleDateString("ko-KR", { year: "numeric", month: "long", day: "numeric", timeZone: "Asia/Seoul" });

function sceneForEvent(event: CareerEvent, nick: string): Scene | null {
  const values = { nick, from: GRADE_LABEL[event.fromGrade ?? ""] ?? "", to: GRADE_LABEL[event.toGrade ?? ""] ?? "" };
  if (event.kind === "PROMOTE" && event.toGrade) {
    const grade = event.toGrade as keyof typeof DESK_OPENED;
    const desk = DESK_OPENED[grade];
    return {
      tone: "praise",
      title: `${values.to} 발령`,
      certificate: { nickname: nick, gradeLabel: values.to, allocation: ALLOCATION[event.toGrade] ?? 0, date: kstDate(event.at) },
      pages: [fill(promotionLine(event.toGrade as Career["grade"]), values)],
      primary: desk ? { label: `${desk.name} 데스크 가 보기`, to: desk.to } : undefined,
    };
  }
  if (event.kind === "DEMOTE" || event.kind === "RETRAIN" || event.kind === "DAY_LIMIT") {
    const [head, body] = scoldLines(event.kind);
    return { tone: "scold", title: fill(head, values), pages: [fill(body, values)], primary: { label: "커리어 보기", to: "/career" } };
  }
  return null;
}

/**
 * 사수를 자처한 슈엔 사장. 수습의 첫 출근 안내, 승진 발령장, 강등·재교육·손실한도 호출을 한 번씩 띄우고,
 * OJT 중에는 화면 구석에 다음 할 일을 붙여 둔다. 무엇을 이미 보여 줬는지는 이 브라우저에 사용자별로 남긴다.
 */
export function MentorHost() {
  const { user, ready } = useAuthUser();
  const career = useCareer();
  const profile = useProfile();
  const route = useRoute();
  const loginPrompt = useLoginPrompt();
  const [scene, setScene] = useState<Scene | null>(null);
  // 정한 장면은 먼저 줄에 세운다. 기억은 줄에 세울 때 남기므로, 띄우기 전에 화면이 바뀌어도 장면이 사라지지 않는다.
  const [queued, setQueued] = useState<Scene | null>(null);
  // 숨긴 OJT 카드는 그 단계 동안만 숨는다. 다음 단계로 넘어가면 다시 나온다.
  const [hiddenStep, setHiddenStep] = useState<string | null>(null);
  const [welcome, setWelcome] = useState(false);
  const [joining, setJoining] = useState(false);
  const engagement = useEngagement();
  const uid = user?.uid ?? null;
  const nick = profile?.nickname || "신입";
  const guest = isGuest(user);
  const fandomCode = engagement?.fandomCode ?? null;
  const step = currentOjtStep(career);

  // 로그인 안 한 첫 방문자에게는 로그인·체험 버튼을 찾기 전에 슈엔이 먼저 말을 건다.
  useEffect(() => {
    if (!ready || user || welcome || !guestModeAvailable() || NO_WELCOME.has(route.name) || !shouldWelcome()) return;
    // 공지 같은 다른 창이 먼저 떠 있으면 닫힌 뒤에 연다.
    const timer = window.setInterval(() => {
      if (document.querySelector("dialog[open]")) return;
      window.clearInterval(timer);
      if (shouldWelcome() && !firebaseAuth.currentUser) setWelcome(true);
    }, 600);
    return () => window.clearInterval(timer);
  }, [ready, user, welcome, route.name]);

  const closeWelcome = () => {
    markWelcomed();
    setWelcome(false);
  };
  const joinAsGuest = async () => {
    if (joining) return;
    setJoining(true);
    try {
      joinedFromWelcome = true;
      await startGuestSession();
      reloadProfile();
      closeWelcome();
      // 체험 계정은 언제나 수습 첫 단계(주력 게임 고르기)부터라 바로 그 자리로 데려간다.
      const first = ojtPlace("FANDOM", null).to;
      navigate(first);
      scrollToHash(first);
    } catch (failure) {
      joinedFromWelcome = false;
      window.alert(authErrorMessage(failure));
    } finally {
      setJoining(false);
    }
  };

  useEffect(() => {
    if (!uid || !career || career.exempt || career.legacy || scene || queued) return;
    const saved = readMentor(uid);
    const newest = career.events[0]?.at ?? null;
    const stepId = currentOjtStep(career)?.id ?? null;
    if (!saved.intro && career.grade === "TRAINEE") {
      writeMentor(uid, { ...saved, intro: true, lastEventAt: newest, step: stepId });
      // 첫 방문 인사에서 바로 체험을 시작했으면 같은 말을 또 하지 않고 OJT로 들어간다.
      if (joinedFromWelcome) return;
      const speech = introSpeech(career.events.some((event) => event.kind === "MIGRATE"), guest);
      const place = ojtPlace(stepId ?? "", fandomCode);
      setQueued({ tone: "info", title: speech.title, pages: speech.pages.map((text) => fill(text, { nick })), primary: { label: stepId ? `${place.place}부터 하기` : "OJT 시작하기", to: stepId ? place.to : "/career" } });
      return;
    }
    if (saved.lastEventAt === undefined) {
      // 이 브라우저에서 처음 보는 사람이면 지난 기록을 다시 틀지 않고 지금부터 센다.
      writeMentor(uid, { ...saved, intro: true, lastEventAt: newest, step: stepId });
      return;
    }
    const fresh = career.events.filter((event) => !saved.lastEventAt || event.at > saved.lastEventAt);
    if (fresh.length) {
      writeMentor(uid, { ...saved, lastEventAt: newest, step: stepId });
      const top = [...fresh].sort((left, right) => (PRIORITY[right.kind] ?? 0) - (PRIORITY[left.kind] ?? 0))[0];
      const next = sceneForEvent(top, nick);
      if (next) setQueued(next);
      return;
    }
    // OJT는 한 단계씩. 단계가 넘어가면 방금 끝낸 걸 짚고 다음 단계 화면으로 데려간다.
    if ((saved.step ?? null) === stepId) return;
    writeMentor(uid, { ...saved, step: stepId });
    if (!saved.step || !stepId) return;
    const total = career.promotion.length;
    const done = career.promotion.filter((item) => item.done).length;
    const place = ojtPlace(stepId, fandomCode);
    setQueued({
      tone: "info",
      title: `OJT ${done}/${total} · 다음은 ${place.place}`,
      pages: [fill(OJT_DONE[saved.step] ?? OJT_HINT[stepId] ?? "", { nick })],
      primary: onOjtPlace(stepId, route) && !place.to.includes("#") ? undefined : { label: `${place.place}로 가기`, to: place.to },
    });
  }, [uid, career, scene, queued, nick, guest, fandomCode, route]);

  // 공지나 로그인 창이 떠 있으면 닫힐 때까지 기다렸다가 띄운다.
  useEffect(() => {
    if (!queued) return;
    const timer = window.setInterval(() => {
      if (document.querySelector("dialog[open]")) return;
      setScene(queued);
      setQueued(null);
    }, 800);
    return () => window.clearInterval(timer);
  }, [queued]);

  const ojtCard = step && hiddenStep !== step.id && !scene && !queued && !welcome
    && route.name !== "login" && route.name !== "terms" && route.name !== "privacy" ? step : undefined;
  const doneCount = career?.promotion.filter((item) => item.done).length ?? 0;
  /* 체험 계정은 수습까지만. 사원 발령을 받으면 가입할 때까지 이 창이 화면을 막는다(서버도 주문을 막는다).
     발령장 같은 다른 장면이 먼저 끝나야 띄우고, 가입 창이 열려 있는 동안에는 비켜 준다. */
  const trialEnded = guest && career !== null && !career.exempt && career.grade !== "TRAINEE"
    && !scene && !queued && !loginPrompt && route.name !== "login" && route.name !== "terms" && route.name !== "privacy";

  const endTrial = async () => {
    if (!window.confirm("체험을 끝내면 지금까지 체험한 자산과 기록으로 돌아올 수 없어요. 체험을 끝낼까요?")) return;
    try {
      await signOut(firebaseAuth);
      navigate("/", { replace: true });
    } catch {
      window.alert("체험을 끝내지 못했어요. 다시 시도해 주세요.");
    }
  };

  return (
    <>
      {welcome && (
        <MentorDialog tone="info" title={WELCOME_SPEECH.title} pages={WELCOME_SPEECH.pages}
          primary={{ label: joining ? "출근하는 중…" : "체험으로 바로 시작", onSelect: () => void joinAsGuest() }}
          dismissLabel="로그인할게요" onDismiss={() => { closeWelcome(); openLoginPrompt(window.location.pathname); }}
          onClose={closeWelcome} />
      )}
      {scene && <MentorDialog {...scene} dismissLabel={scene.tone === "scold" ? "죄송합니다, 사장님" : "네, 사장님"} onClose={() => setScene(null)} />}
      {trialEnded && (
        <MentorDialog tone="praise" locked title={TRIAL_GATE_SPEECH.title} pages={TRIAL_GATE_SPEECH.pages.map((text) => fill(text, { nick }))}
          primary={{ label: "가입하고 이어가기", onSelect: () => openLoginPrompt(window.location.pathname) }}
          dismissLabel="체험 끝내기" onClose={() => void endTrial()} />
      )}
      {ojtCard && (
        <MentorOjtCard
          line={(onOjtPlace(ojtCard.id, route) ? OJT_HERE[ojtCard.id] : OJT_HINT[ojtCard.id]) ?? ojtCard.label}
          to={onOjtPlace(ojtCard.id, route) ? null : ojtPlace(ojtCard.id, fandomCode).to}
          done={doneCount} total={career?.promotion.length ?? 0}
          onHide={() => setHiddenStep(ojtCard.id)} />
      )}
    </>
  );
}

/**
 * OJT 중 화면 구석에 붙는 작은 대화창. 큰 대화창처럼 슈엔이 서 있고, 지금 단계에서 할 일을 한 글자씩 말한다.
 * "이어서"는 그 단계를 하는 화면으로 바로 간다. 이미 그 화면이면 버튼 없이 여기서 할 일만 말한다.
 */
function MentorOjtCard({ line, to, done, total, onHide }: { line: string; to: string | null; done: number; total: number; onHide: () => void }) {
  const typing = useTypewriter(line);
  return (
    <aside className="mentor-ojt" aria-label="OJT 진행">
      <MentorPortrait variant="mini" talking={!typing.done} />
      <div className="mentor-ojt-box">
        <p className="mentor-nameplate">
          슈엔 사장<span className="mentor-nameplate-tag">OJT {done}/{total}</span>
        </p>
        <p className="vh" aria-live="polite">{line}</p>
        <p className="mentor-ojt-line" aria-hidden="true" onClick={typing.skip}>
          {typing.shown}
          {!typing.done && <span className="mentor-caret" />}
        </p>
        {to && <Link className="mentor-button is-strong is-small" to={to} onClick={() => scrollToHash(to)}>이어서</Link>}
      </div>
      <button type="button" className="mentor-ojt-close" aria-label="OJT 안내 숨기기" onClick={onHide}>
        <svg viewBox="0 0 16 16" width="14" height="14" aria-hidden="true"><path d="M3.5 3.5l9 9m0-9l-9 9" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" /></svg>
      </button>
    </aside>
  );
}
