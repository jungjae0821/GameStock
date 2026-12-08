/*
 * 슈엔 일러스트의 대기 동작. 그림 한 장뿐이라 몸 전체를 움직이되, 같은 동작이 되풀이돼 보이지 않게 만든다.
 *
 * - 숨쉬기: 들이쉬기가 내쉬기보다 짧은 비대칭 곡선. 어깨가 살짝 올라가고 가슴 쪽이 조금 늘어난다.
 * - 무게 이동: 주기가 서로 나눠떨어지지 않는 사인 세 개를 더해서, 몇 분을 봐도 같은 모양이 다시 나오지 않는다.
 * - 시선: 마우스 쪽으로 몸이 아주 조금 돌아간다. 스프링으로 따라가서 뚝 끊기지 않는다.
 * - 말하기: 0.4초마다 똑같이 까딱이지 않고, 불규칙한 간격·세기로 고개를 튕긴 뒤 스프링이 알아서 가라앉힌다.
 *   말을 멈추면 그 자리에서 멈추지 않고 자연스럽게 제자리로 돌아온다.
 *
 * 화면에 있는 초상 전부를 requestAnimationFrame 하나로 돌리고, 탭이 가려지면 멈춘다.
 * React 상태를 거치지 않고 transform만 직접 쓴다.
 */

type Spring = { x: number; v: number };

type Entry = {
  el: HTMLElement;
  /** 시선 따라가기 세기. 얼굴만 나오는 작은 원은 0. */
  look: number;
  talking: boolean;
  seed: number;
  rect: DOMRect | null;
  rectAt: number;
  lookX: Spring;
  lookY: Spring;
  nod: Spring;
  tilt: Spring;
  nextBeat: number;
};

const entries = new Set<Entry>();
let frame = 0;
let last = 0;
let pointer: { x: number; y: number } | null = null;

const TAU = Math.PI * 2;

/** 감쇠 스프링 한 걸음. stiffness가 클수록 빨리, damping이 작을수록 더 출렁인다. */
function step(spring: Spring, target: number, stiffness: number, damping: number, dt: number) {
  const force = (target - spring.x) * stiffness - spring.v * damping;
  spring.v += force * dt;
  spring.x += spring.v * dt;
}

/** 0~1을 되풀이하는 숨 곡선. 앞 38%에 들이쉬고 나머지 동안 천천히 내쉰다. */
function breath(t: number) {
  const phase = t % 1;
  const inhale = 0.38;
  const warped = phase < inhale ? (phase / inhale) * 0.5 : 0.5 + ((phase - inhale) / (1 - inhale)) * 0.5;
  return (1 - Math.cos(warped * TAU)) / 2;
}

function tick(now: number) {
  frame = 0;
  // 탭을 오래 가렸다 돌아와도 한 번에 크게 튀지 않도록 한 걸음을 짧게 자른다.
  const dt = Math.min(0.05, last ? (now - last) / 1000 : 0.016);
  last = now;
  const t = now / 1000;

  for (const entry of entries) {
    const s = entry.seed;

    const b = breath(t / 4.4 + s);
    const swayDeg = 0.42 * Math.sin(TAU * (t / 9.7 + s)) + 0.22 * Math.sin(TAU * (t / 6.3 + s * 2.1)) + 0.12 * Math.sin(TAU * (t / 13.9 + s * 3.7));
    const driftX = 1.1 * Math.sin(TAU * (t / 11.3 + s * 1.3)) + 0.5 * Math.sin(TAU * (t / 7.1 + s * 0.7));

    let targetX = 0;
    let targetY = 0;
    if (entry.look > 0 && pointer) {
      if (!entry.rect || now - entry.rectAt > 500) {
        entry.rect = entry.el.getBoundingClientRect();
        entry.rectAt = now;
      }
      const r = entry.rect;
      // 화면 거리로 나눠 tanh로 눌러서, 커서가 멀리 있어도 몸이 과하게 돌아가지 않는다.
      targetX = Math.tanh((pointer.x - (r.left + r.width / 2)) / 420);
      targetY = Math.tanh((pointer.y - (r.top + r.height * 0.3)) / 420);
    }
    step(entry.lookX, targetX, 18, 7, dt);
    step(entry.lookY, targetY, 18, 7, dt);

    if (entry.talking && now >= entry.nextBeat) {
      // 음절마다 한 번 튕기는 느낌. 세기와 간격을 매번 다르게 한다.
      const strength = 0.55 + Math.random() * 0.45;
      entry.nod.v -= 30 * strength;
      entry.tilt.v += (Math.random() - 0.35) * 14 * strength;
      entry.nextBeat = now + 150 + Math.random() * 190;
    }
    step(entry.nod, 0, 260, 15, dt);
    step(entry.tilt, 0, 180, 13, dt);

    const lean = entry.talking ? 0.35 : 0;
    const look = entry.look;
    const rotate = swayDeg + entry.lookX.x * 1.2 * look + entry.tilt.x * 0.9 - lean * 0.4;
    const x = driftX + entry.lookX.x * 2.5 * look;
    const y = -0.9 * b + entry.nod.x + entry.lookY.x * 1.2 * look;
    const rotY = entry.lookX.x * 4 * look;
    const rotX = -entry.lookY.x * 2 * look;
    const sx = 1 + 0.004 * b;
    const sy = 1 + 0.009 * b;

    entry.el.style.transform =
      `perspective(900px) translate3d(${x.toFixed(2)}px, ${y.toFixed(2)}px, 0) ` +
      `rotateX(${rotX.toFixed(3)}deg) rotateY(${rotY.toFixed(3)}deg) rotate(${rotate.toFixed(3)}deg) ` +
      `scale(${sx.toFixed(4)}, ${sy.toFixed(4)})`;
  }

  schedule();
}

function schedule() {
  if (frame || entries.size === 0 || document.hidden) return;
  frame = requestAnimationFrame(tick);
}

function onPointer(event: PointerEvent) {
  if (event.pointerType === "touch") return;
  pointer = { x: event.clientX, y: event.clientY };
}
function onLeave() { pointer = null; }
function onVisibility() {
  last = 0;
  schedule();
}
function onResize() {
  for (const entry of entries) entry.rect = null;
}

function listen(on: boolean) {
  const method = on ? "addEventListener" : "removeEventListener";
  window[method]("pointermove", onPointer as EventListener, { passive: true } as AddEventListenerOptions);
  document.documentElement[method]("pointerleave", onLeave);
  document[method]("visibilitychange", onVisibility);
  window[method]("resize", onResize);
  window[method]("scroll", onResize, { passive: true, capture: true } as AddEventListenerOptions);
}

const reducedMotion = () => typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

/** el을 움직이기 시작한다. 돌려받은 함수로 말하는 중인지 알려 주고, release로 멈춘다. */
export function animatePortrait(el: HTMLElement, look: number) {
  if (reducedMotion()) return { setTalking: () => {}, release: () => {} };
  const entry: Entry = {
    el, look, talking: false, seed: Math.random(), rect: null, rectAt: 0,
    lookX: { x: 0, v: 0 }, lookY: { x: 0, v: 0 }, nod: { x: 0, v: 0 }, tilt: { x: 0, v: 0 }, nextBeat: 0,
  };
  if (entries.size === 0) listen(true);
  entries.add(entry);
  schedule();
  return {
    setTalking(talking: boolean) {
      if (talking && !entry.talking) entry.nextBeat = performance.now() + 60;
      entry.talking = talking;
    },
    release() {
      entries.delete(entry);
      el.style.transform = "";
      if (entries.size === 0) {
        listen(false);
        if (frame) cancelAnimationFrame(frame);
        frame = 0;
        last = 0;
      }
    },
  };
}
