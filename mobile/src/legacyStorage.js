import AsyncStorage from '@react-native-async-storage/async-storage';

// gamestock에서 syuen으로 이름을 바꾸기 전에 저장한 값을 잃지 않게 한다.
// 새 키(syuen…)에 값이 없으면 같은 이름의 옛 키(gamestock…)를 읽어 새 키로 옮기고, 옛 키는 지운다.
const LEGACY_PREFIX = 'gamestock';
const CURRENT_PREFIX = 'syuen';

export async function getStoredItem(key) {
  const value = await AsyncStorage.getItem(key);
  if (value !== null || !key.startsWith(CURRENT_PREFIX)) return value;
  const legacyKey = LEGACY_PREFIX + key.slice(CURRENT_PREFIX.length);
  const legacy = await AsyncStorage.getItem(legacyKey);
  if (legacy !== null) {
    await AsyncStorage.setItem(key, legacy).catch(() => {});
    await AsyncStorage.removeItem(legacyKey).catch(() => {});
  }
  return legacy;
}
