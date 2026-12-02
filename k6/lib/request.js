export function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

export function requiredEnv(name) {
  const value = __ENV[name];
  if (!value) {
    throw new Error(`환경 변수 ${name} 가 필요합니다.`);
  }
  return value;
}

export function jsonParams(name, token, extraHeaders, extraTags) {
  const headers = Object.assign({ 'Content-Type': 'application/json' }, extraHeaders || {});
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return { headers, tags: Object.assign({ name }, extraTags || {}), timeout: '10s' };
}

export function jsonField(res, path) {
  try {
    return res.json(path);
  } catch (e) {
    return null;
  }
}
