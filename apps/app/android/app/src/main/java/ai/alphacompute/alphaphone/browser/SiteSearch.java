package ai.alphacompute.alphaphone.browser;

/**
 * The script that searches a site with its own search field: it puts the owner's words in the first
 * enabled search field of the page and submits its form, or presses Enter in a field that has no
 * form. It answers {@link #SUBMITTED}, {@link #MISSING} where the loaded document has no such field,
 * or {@link #LOADING} where the document is still loading and may yet get one. It never reads the
 * page, and never touches a password or hidden field. Pure JVM, so the quoting is tested on the host.
 */
public final class SiteSearch {
  public static final String SUBMITTED = "submitted", MISSING = "missing", LOADING = "loading";
  public static final int MAX_QUERY = 512;

  private static final String FIELDS =
      "input[type=search],input[role=searchbox],textarea[role=searchbox],[role=search] input:not([type=hidden]):not([type=submit]):not([type=button]):not([type=reset]):not([type=image]):not([type=checkbox]):not([type=radio]):not([type=file]),"
          + "[role=search] textarea,input[name=q],textarea[name=q],input[name=search],input[name=query],"
          + "input[name=s],input[name=k],input[name=search_query],input[name=field-keywords],"
          + "input[aria-label*=earch i],textarea[aria-label*=earch i],input[placeholder*=earch i]";

  private SiteSearch() {}

  /** Whether {@code query} is words this script may carry: not empty and within the search limit. */
  public static boolean valid(String query) {
    return query != null && !query.trim().isEmpty() && query.length() <= MAX_QUERY;
  }

  /** {@code value} as a JavaScript string literal, every character outside plain letters, digits and spaces escaped. */
  public static String literal(String value) {
    StringBuilder out = new StringBuilder("\"");
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == ' ') out.append(c);
      else out.append(String.format("\\u%04x", (int) c));
    }
    return out.append('"').toString();
  }

  /** The script for {@code query}, which evaluates to one of the three answers. */
  public static String script(String query) {
    return "(function(q){"
        + "var all=document.querySelectorAll(" + literal(FIELDS) + "),field=null;"
        + "var textTypes=/^(?:|text|search|email|url|tel|number)$/i;"
        + "function shown(e){"
        + "if(e.closest&&e.closest('[aria-hidden=\"true\"],[hidden],[inert]'))return false;"
        + "if(typeof window!=='undefined'&&window.getComputedStyle){"
        + "var cs=window.getComputedStyle(e);if(cs&&(cs.display==='none'||cs.visibility==='hidden'))return false;}"
        + "if(e.getBoundingClientRect){var r=e.getBoundingClientRect();if(r.width<=0||r.height<=0)return false;}"
        + "return true;}"
        + "for(var i=0;i<all.length;i++){var e=all[i];"
        + "if(e.disabled||e.readOnly)continue;"
        + "if(e.tagName!=='TEXTAREA'&&!textTypes.test(e.type||''))continue;"
        + "if(/password|one-time-code|cc-number|cc-csc|cc-exp/i.test(e.getAttribute('autocomplete')||''))continue;"
        + "if(e.closest&&e.closest('[data-secret]'))continue;"
        + "if(e.form&&e.form.querySelector('input[type=password]'))continue;"
        + "if(!shown(e))continue;"
        + "field=e;break;}"
        + "if(!field)return document.readyState==='complete'?" + literal(MISSING) + ":" + literal(LOADING) + ";"
        + "var proto=field instanceof HTMLTextAreaElement?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
        + "Object.getOwnPropertyDescriptor(proto,'value').set.call(field,q);"
        + "field.dispatchEvent(new Event('input',{bubbles:true}));"
        + "field.dispatchEvent(new Event('change',{bubbles:true}));"
        + "if(field.form){if(field.form.requestSubmit)field.form.requestSubmit();else field.form.submit();}"
        + "else['keydown','keypress','keyup'].forEach(function(t){"
        + "field.dispatchEvent(new KeyboardEvent(t,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));});"
        + "return " + literal(SUBMITTED) + ";"
        + "})(" + literal(query) + ")";
  }

  /** The answer the engine returned for the script: a JSON string, or anything else where it did not run. */
  public static String answer(String raw) {
    if (raw == null || raw.length() < 2 || raw.charAt(0) != '"' || raw.charAt(raw.length() - 1) != '"') return LOADING;
    String value = raw.substring(1, raw.length() - 1);
    return SUBMITTED.equals(value) || MISSING.equals(value) ? value : LOADING;
  }
}
