import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { animatePortrait } from "./portraitMotion";

/*
 * 슈엔 일러스트. 전신 그림 한 장(/characters/shuen.webp)을 잘라서 큰 대화창에는 상반신(bust),
 * 작은 OJT 대화창에는 작은 상반신(mini), 얼굴만 필요하면 face를 보여 준다. 그림을 못 읽으면 브랜드 마크로 대신하고,
 * 한 번 실패하면 다른 곳에서도 다시 받으려 하지 않는다.
 * 가만히 서 있지 않도록 그림을 감싼 몸(.mentor-portrait-body)을 portraitMotion.ts가 움직인다:
 * 비대칭 숨쉬기, 되풀이돼 보이지 않는 무게 이동, 마우스 쪽으로 살짝 돌아보기, 말할 때 불규칙하게 튕기는 고개.
 */
export const SHUEN_ILLUSTRATION = "/characters/shuen.webp";
const FALLBACK = "/brand/shuen-mark.png";

let missing = false;
const listeners = new Set<() => void>();
const markMissing = () => {
  if (missing) return;
  missing = true;
  for (const listener of listeners) listener();
};
const useMissing = () => useSyncExternalStore(
  (listener) => { listeners.add(listener); return () => listeners.delete(listener); },
  () => missing,
  () => missing,
);

type Props = { variant: "bust" | "mini" | "face"; talking?: boolean };

export function MentorPortrait({ variant, talking = false }: Props) {
  const failed = useMissing();
  const bodyRef = useRef<HTMLSpanElement>(null);
  const motion = useRef<ReturnType<typeof animatePortrait> | null>(null);
  useEffect(() => {
    const el = bodyRef.current;
    if (!el) return undefined;
    const handle = animatePortrait(el, variant === "face" ? 0 : variant === "mini" ? 0.6 : 1);
    motion.current = handle;
    return () => { handle.release(); motion.current = null; };
  }, [variant, failed]);
  useEffect(() => { motion.current?.setTalking(talking); }, [talking, variant, failed]);
  return (
    <span className={`mentor-portrait is-${variant}${talking ? " is-talking" : ""}${failed ? " is-fallback" : ""}`} aria-hidden="true">
      {failed
        ? <img src={FALLBACK} alt="" />
        : (
          <span className="mentor-portrait-body" ref={bodyRef}>
            <img src={SHUEN_ILLUSTRATION} alt="" decoding="async" onError={markMissing} />
          </span>
        )}
    </span>
  );
}

const reducedMotion = () => typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

/**
 * 대사를 한 글자씩 보여 준다. 움직임을 줄이도록 설정했으면 바로 다 보여 준다.
 * skip()을 부르면 남은 글자를 한꺼번에 채운다.
 */
export function useTypewriter(text: string, speedMs = 26): { shown: string; done: boolean; skip: () => void } {
  const letters = Array.from(text);
  const [count, setCount] = useState(() => (reducedMotion() ? letters.length : 0));
  const [source, setSource] = useState(text);
  if (source !== text) {
    setSource(text);
    setCount(reducedMotion() ? letters.length : 0);
  }
  const total = letters.length;
  useEffect(() => {
    if (count >= total) return;
    const timer = window.setTimeout(() => setCount((current) => Math.min(total, current + 1)), speedMs);
    return () => window.clearTimeout(timer);
  }, [count, total, speedMs]);
  return { shown: letters.slice(0, count).join(""), done: count >= total, skip: () => setCount(total) };
}
