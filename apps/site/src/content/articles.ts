// spec/site/index.md, "Each solution and each article has its own public address"
import type { Article } from "./model.ts";
import { article as securePhoneRequirementsForGovernment } from "./articles/secure-phone-requirements-for-government.ts";
import { article as csfcMobileAccessExplained } from "./articles/csfc-mobile-access-explained.ts";
import { article as cmmcMobileDevicesCui } from "./articles/cmmc-mobile-devices-cui.ts";
import { article as mostSecurePhonesForBusiness } from "./articles/most-secure-phones-for-business.ts";
import { article as customAndroidOsGuide } from "./articles/custom-android-os-guide.ts";
import { article as androidVerifiedBootAndUpdates } from "./articles/android-verified-boot-and-updates.ts";
import { article as kioskModeVsDedicatedDevicesVsCustomLauncher } from "./articles/kiosk-mode-vs-dedicated-devices-vs-custom-launcher.ts";
import { article as degoogledAndroidForOrganizations } from "./articles/degoogled-android-for-organizations.ts";
import { article as onDeviceAiVsCloudAiPrivacy } from "./articles/on-device-ai-vs-cloud-ai-privacy.ts";
import { article as aiAgentPermissionsAndApprovals } from "./articles/ai-agent-permissions-and-approvals.ts";
import { article as encryptedPhonesWhatEncryptionProtects } from "./articles/encrypted-phones-what-encryption-protects.ts";
import { article as byodVsCorporateOwnedDevices } from "./articles/byod-vs-corporate-owned-devices.ts";
import { article as ruggedPhoneRatingsMilStd810hIp } from "./articles/rugged-phone-ratings-mil-std-810h-ip.ts";
import { article as fieldServiceMobileDevices } from "./articles/field-service-mobile-devices.ts";
import { article as frontlineWorkerTechnology } from "./articles/frontline-worker-technology.ts";
import { article as hipaaAndSmartphones } from "./articles/hipaa-and-smartphones.ts";
import { article as buildingACustomAndroidDevice } from "./articles/building-a-custom-android-device.ts";
import { article as whiteLabelVsCustomDesignedDevices } from "./articles/white-label-vs-custom-designed-devices.ts";
import { article as roleBasedHomeScreenDesign } from "./articles/role-based-home-screen-design.ts";
import { article as zeroTrustForMobileDevices } from "./articles/zero-trust-for-mobile-devices.ts";

export const articles: readonly Article[] = [
  securePhoneRequirementsForGovernment,
  csfcMobileAccessExplained,
  cmmcMobileDevicesCui,
  mostSecurePhonesForBusiness,
  customAndroidOsGuide,
  androidVerifiedBootAndUpdates,
  kioskModeVsDedicatedDevicesVsCustomLauncher,
  degoogledAndroidForOrganizations,
  onDeviceAiVsCloudAiPrivacy,
  aiAgentPermissionsAndApprovals,
  encryptedPhonesWhatEncryptionProtects,
  byodVsCorporateOwnedDevices,
  ruggedPhoneRatingsMilStd810hIp,
  fieldServiceMobileDevices,
  frontlineWorkerTechnology,
  hipaaAndSmartphones,
  buildingACustomAndroidDevice,
  whiteLabelVsCustomDesignedDevices,
  roleBasedHomeScreenDesign,
  zeroTrustForMobileDevices,
];
