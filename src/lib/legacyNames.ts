/*
 * gamestock에서 syuen으로 이름을 바꾸기 전에 쓰던 이름들을 계속 받기 위한 모음.
 *
 * - 이미 설치된 예전 앱은 WebView에 옛 이벤트 이름(gamestock-native-*)을 보내고,
 *   로그인 후 옛 스킴(gamestock://)으로 돌아온다. 사용자가 앱을 업데이트할 때까지 함께 받는다.
 * - 브라우저에 남은 옛 저장 키(gamestock…)는 처음 불러올 때 새 키(syuen…)로 한 번 옮긴다.
 */

export const NATIVE_AUTH_EVENTS = ["syuen-native-auth", "gamestock-native-auth"] as const;
export const NATIVE_THEME_EVENTS = ["syuen-native-theme", "gamestock-native-theme"] as const;
export const MOBILE_RETURN_PROTOCOLS = ["syuen:", "gamestock:"] as const;

const LEGACY_PREFIX = "gamestock";
const CURRENT_PREFIX = "syuen";
/* 예전 앱이 직접 쓰고 읽는 키라서 옮기면 예전 앱의 로그아웃이 동작하지 않는다. */
const KEEP_AS_IS = new Set(["gamestock-native-signout"]);

/** 옛 저장 키를 새 키로 옮긴다. 새 키에 이미 값이 있으면 새 값을 남기고 옛 값만 지운다. */
export function migrateLegacyStorage(storage: Storage): void {
  const legacyKeys: string[] = [];
  for (let index = 0; index < storage.length; index += 1) {
    const key = storage.key(index);
    if (key && key.startsWith(LEGACY_PREFIX) && !KEEP_AS_IS.has(key)) legacyKeys.push(key);
  }
  for (const legacyKey of legacyKeys) {
    const value = storage.getItem(legacyKey);
    const currentKey = CURRENT_PREFIX + legacyKey.slice(LEGACY_PREFIX.length);
    if (value !== null && storage.getItem(currentKey) === null) storage.setItem(currentKey, value);
    storage.removeItem(legacyKey);
  }
}

if (typeof window !== "undefined") {
  for (const area of ["localStorage", "sessionStorage"] as const) {
    try {
      migrateLegacyStorage(window[area]);
    } catch {
      /* 저장소를 못 쓰는 환경(사생활 보호 창 등)에서는 옮길 것도 없다. */
    }
  }
}
