const focuses = new Set([
  'Custom OS and hardware', 'Alpha OS and integrations', 'Custom phone',
  'Field handheld', 'Tablet', 'Other form factor',
]);
const maxBytes = 8192;
const limits = { company: 80, email: 120, job: 650, focus: 80, count: 48 };
const mailbox = /^[a-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\.[a-z0-9!#$%&'*+/=?^_`{|}~-]+)*@(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$/i;

function validate(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) return;
  if ('website' in data && data.website !== '') return;
  const clean = {};
  for (const [key, limit] of Object.entries(limits)) {
    const raw = key === 'count' && !('count' in data) ? '' : data[key];
    if (typeof raw !== 'string' || raw.length > limit || (key !== 'count' && !raw.trim())) return;
    if ([...raw].some(char => (char < ' ' && !'\r\n\t'.includes(char)) || char.charCodeAt(0) === 127)) return;
    if (key !== 'job' && /[\t\r\n\u2028\u2029]/.test(raw)) return;
    clean[key] = raw.trim();
  }
  if (mailbox.test(clean.email) && focuses.has(clean.focus)) return clean;
}

export function localLimit() {
  const windows = new Map();
  return key => {
    const now = Date.now();
    let slot = windows.get(key);
    if (!slot || slot.until <= now) {
      if (windows.size >= 4096) windows.delete(windows.keys().next().value);
      slot = { until: now + 60_000, used: 0 };
      windows.set(key, slot);
    }
    return ++slot.used <= 6;
  };
}

export async function inquiry(request, { allow, deliver }) {
  const reply = (status, data = { ok: false }, headers = {}) =>
    globalThis.Response.json(data, { status, headers: { 'Cache-Control': 'no-store', ...headers } });
  if (request.method !== 'POST') return reply(405, undefined, { Allow: 'POST' });
  if (request.headers.get('origin') !== new globalThis.URL(request.url).origin) return reply(403);
  if (!/^application\/json(?:\s*;|$)/i.test(request.headers.get('content-type') || '')) return reply(415);
  if (Number(request.headers.get('content-length')) > maxBytes) return reply(413);
  try {
    if (!await allow()) return reply(429, undefined, { 'Retry-After': '60' });
  } catch { return reply(503); }
  let body;
  try {
    const reader = request.body.getReader();
    const bytes = new Uint8Array(maxBytes);
    let length = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (length + value.length > maxBytes) {
        reader.cancel().catch(() => {});
        return reply(413);
      }
      bytes.set(value, length);
      length += value.length;
    }
    body = validate(JSON.parse(new globalThis.TextDecoder('utf8', { fatal: true }).decode(bytes.subarray(0, length))));
  } catch { return reply(400); }
  if (!body) return reply(400);
  try { await deliver(body); }
  catch { return reply(503); }
  return reply(201, { ok: true });
}

export async function sendInquiry(env, { company, email, job, focus, count }) {
  const to = env.INQUIRY_TO;
  if (typeof to !== 'string' || to.length > 254 || !mailbox.test(to)) throw new Error('Recipient unavailable');
  const sent = await env.EMAIL.send({
    from: 'inquiries@contact.alphaphone.dev', to, replyTo: email,
    subject: 'Alpha Enterprise project inquiry',
    text: ['Company: ' + company, 'Work email: ' + email, 'Project focus: ' + focus,
      'Fleet size: ' + (count || 'Unspecified'), '', job].join('\n'),
  });
  if (!sent?.messageId) throw new Error('Delivery unconfirmed');
}
