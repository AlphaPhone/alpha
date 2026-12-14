import { inquiry, localLimit, sendInquiry } from './inquiry.mjs';

const limit = localLimit();
const encoder = new globalThis.TextEncoder();

function authorized(request, secret) {
  if (!secret || secret.length < 32) return false;
  const expected = encoder.encode('Bearer ' + secret);
  const actual = encoder.encode(request.headers.get('authorization') || '');
  if (actual.length !== expected.length) return false;
  let difference = 0;
  for (let i = 0; i < expected.length; i++) difference |= actual[i] ^ expected[i];
  return difference === 0;
}

export default {
  async fetch(request, env) {
    if (new globalThis.URL(request.url).pathname !== '/api/inquiries' || !authorized(request, env.INQUIRY_KEY)) {
      return new globalThis.Response(null, { status: 404 });
    }
    return inquiry(request, {
      allow: async () => env.INQUIRY_LIMITER
        ? (await env.INQUIRY_LIMITER.limit({ key: 'contact-form' })).success
        : limit('contact-form'),
      deliver: body => sendInquiry(env, body),
    });
  },
};
