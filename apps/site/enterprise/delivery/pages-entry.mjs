import { inquiry, localLimit } from './inquiry.mjs';
import { relay } from './relay.mjs';

const limit = localLimit();

export default {
  fetch(request, env) {
    if (new globalThis.URL(request.url).pathname !== '/api/inquiries') return env.ASSETS.fetch(request);
    return inquiry(request, {
      allow: () => limit(request.headers.get('CF-Connecting-IP') || 'unknown'),
      deliver: data => relay(
        { origin: env.INQUIRY_ORIGIN, key: env.INQUIRY_KEY },
        (url, init) => env.INQUIRY_RELAY.fetch(url, init)
      )(data),
    });
  },
};
