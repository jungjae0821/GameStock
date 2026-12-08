/*
 * 슈엔이 이미 한 말. 이 브라우저에만 사용자별로 남긴다. 저장소를 못 쓰면 이번 세션 동안만 기억하고,
 * 다음에 다시 보여 주는 정도로 끝난다(서버 상태에는 영향이 없다).
 */

/** step: 마지막으로 안내한 OJT 단계. 바뀌면 방금 끝낸 단계를 칭찬하고 다음 단계로 데려간다. */
export type MentorMemory = { intro?: boolean; lastEventAt?: string | null; desks?: string[]; step?: string | null };

const PREFIX = "syuen-mentor:";
const KEY = (uid: string) => `${PREFIX}${uid}`;
const WELCOME_KEY = "syuen-mentor-welcomed";
const session = new Map<string, MentorMemory>();
let welcomedThisSession = false;

export function readMentor(uid: string): MentorMemory {
  try {
    const raw = window.localStorage.getItem(KEY(uid));
    if (raw) return JSON.parse(raw) as MentorMemory;
  } catch { /* 저장소를 못 쓰면 세션 기억으로 대신한다. */ }
  return session.get(uid) ?? {};
}

export function writeMentor(uid: string, memory: MentorMemory): void {
  session.set(uid, memory);
  try { window.localStorage.setItem(KEY(uid), JSON.stringify(memory)); } catch { /* 세션 기억만 남는다. */ }
}

/**
 * 로그인 전 첫 방문 인사를 띄워도 되는지. 이 브라우저에서 이미 인사했거나, 누군가 슈엔과 이야기한 기록이
 * 남아 있으면(전에 쓰던 사람) 띄우지 않는다.
 */
export function shouldWelcome(): boolean {
  if (welcomedThisSession) return false;
  try {
    if (window.localStorage.getItem(WELCOME_KEY)) return false;
    for (let index = 0; index < window.localStorage.length; index += 1) {
      if (window.localStorage.key(index)?.startsWith(PREFIX)) return false;
    }
  } catch { /* 저장소를 못 쓰면 이번 세션에 한 번만 인사한다. */ }
  return true;
}

export function markWelcomed(): void {
  welcomedThisSession = true;
  try { window.localStorage.setItem(WELCOME_KEY, "1"); } catch { /* 세션 기억만 남는다. */ }
}
