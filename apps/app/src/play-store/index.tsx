// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"
export { PlayStorePage } from "./PlayStorePage.tsx";
export {
  PlayStoreBridge,
  livePlayStoreBridge,
  playStore,
  playStoreBridgeLayer,
} from "./playStore.vibe";
export {
  createLivePlayStorePort,
  unavailablePlayStorePort,
  type PlayBridgeStatus,
  type PlayStorePort,
} from "./bridge.ts";
