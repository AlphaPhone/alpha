export function relay({ origin, key }, send = globalThis.fetch) {
  if (!/^https:\/\/alpha-phone-inquiries\.[a-z0-9-]+\.workers\.dev$/.test(origin) || !key || key.length < 32) {
    throw new Error('Invalid inquiry relay configuration');
  }
  return async data => {
    const response = await send(origin + '/api/inquiries', {
      method: 'POST', redirect: 'manual', signal: globalThis.AbortSignal.timeout(12000),
      headers: { 'content-type': 'application/json', origin, authorization: 'Bearer ' + key },
      body: JSON.stringify(data),
    });
    if (response.status !== 201 || (await response.json()).ok !== true) {
      throw new Error('Inquiry delivery failed');
    }
  };
}
