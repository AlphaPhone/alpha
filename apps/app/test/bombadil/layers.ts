// spec/app/home/index.md, "The Apps tile and Apps drawer are suppressed on Home"; spec/app/notices/toasts.md, "Story: Read a toast before it goes"
import { always } from "@antithesishq/bombadil";
import { extract } from "@antithesishq/bombadil/browser";

const homeDrawer = extract(({ document }) => document.querySelector("[data-alpha-home-layer] [data-alpha-apps-drawer]") !== null);
const toasts = extract(({ document }) =>
  document.querySelectorAll("[role=status][data-host-chrome], [data-alpha-toast-region] [role=status]").length);

/** Home does not display the Apps drawer. */
export const homeSuppressesAppsDrawer = always(() => !homeDrawer.current);

/** At most one transient toast notice is displayed on screen at a time. */
export const atMostOneVisibleToast = always(() => toasts.current <= 1);
