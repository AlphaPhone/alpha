export default {
  fetch(request) {
    const { pathname, search } = new globalThis.URL(request.url);
    return globalThis.Response.redirect(`https://alphaphone.dev${pathname}${search}`, 308);
  },
};
