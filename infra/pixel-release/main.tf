terraform {
  required_version = ">= 1.5"

  backend "gcs" {
    prefix = "alpha/pixel-release"
  }

  required_providers {
    google = {
      source  = "hashicorp/google"
      version = "~> 7.0"
    }
  }
}

variable "qa_readers" {
  type        = set(string)
  description = "Google IAM user or group members allowed to fetch named APK and signed Pixel QA objects."
  default     = []

  validation {
    condition = alltrue([
      for member in var.qa_readers : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$", member))
    ])
    error_message = "Name each QA reader as user:email or group:email."
  }
}

variable "qualification_readers" {
  type        = set(string)
  description = "Named spare-device operators who can retrieve signed artifacts from the isolated qualification bucket."
  default     = []

  validation {
    condition = alltrue([
      for member in var.qualification_readers : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$", member))
    ])
    error_message = "Name each qualification reader as user:email or group:email."
  }
}

variable "resolution_operators" {
  type        = set(string)
  description = "Named users or groups allowed to submit private, device-bound recovery challenges and retrieve reviewed signatures."
  default     = []

  validation {
    condition = alltrue([
      for member in var.resolution_operators : can(regex("^(user|group):[^@[:space:]]+@[^@[:space:]]+$", member))
    ])
    error_message = "Name each recovery operator as user:email or group:email."
  }
}

locals {
  project         = "alpha-aosp-lab-20261024"
  project_number  = "484320254111"
  zone            = "us-east1-b"
  region          = "us-east1"
  artifact_bucket = "alpha-aosp-lab-20261024-private-apks"
  repository_id   = "1396333361"
  owner_id        = "361904485"
  workflow_ref    = "AlphaPhone/alpha/.github/workflows/release-pixel.yml@refs/heads/main"
  signer_commit   = regex("uses: AlphaPhone/alpha/[.]github/workflows/pixel-sign[.]yml@([0-9a-f]{40})\\s", file("${path.module}/../../.github/workflows/pixel-compute.yml"))[0]
  last_legacy_run = {
    pixel   = 53
    host    = 37
    publish = 9
    pilot   = 14
  }
  pilot_workflow = "AlphaPhone/alpha/.github/workflows/release-os-ota-signing.yml@refs/heads/main"
  pilot_cutoff   = "(assertion.workflow_ref != '${local.pilot_workflow}' || int(assertion.run_number) > ${local.last_legacy_run.pilot})"
  dispatchers = {
    build = google_service_account.dispatch.member
    sign  = google_service_account.sign_dispatch.member
  }
  host_workflow = "AlphaPhone/alpha/.github/workflows/pixel-host.yml@refs/heads/main"
  name          = "alpha-pixel-release"
  bake          = "alpha-pixel-bake"
  subnet_cidr   = "10.209.0.0/28"
  guest_ips = {
    build = cidrhost(local.subnet_cidr, 2)
    sign  = cidrhost(local.subnet_cidr, 3)
  }
}

provider "google" {
  project = local.project
  region  = local.region
  zone    = local.zone
}

data "google_project" "release" {
  project_id = local.project
}

resource "google_project_service" "release" {
  for_each = toset([
    "cloudquotas.googleapis.com",
    "cloudresourcemanager.googleapis.com",
    "compute.googleapis.com",
    "iam.googleapis.com",
    "iamcredentials.googleapis.com",
    "iap.googleapis.com",
    "oslogin.googleapis.com",
    "storage.googleapis.com",
    "sts.googleapis.com",
  ])

  project                    = local.project
  service                    = each.value
  disable_on_destroy         = false
  disable_dependent_services = false

  lifecycle {
    precondition {
      condition     = tostring(data.google_project.release.number) == local.project_number
      error_message = "The Alpha release project number must match the enrolled release project."
    }
  }
}

data "google_compute_snapshot" "pixel_input" {
  project = local.project
  name    = jsondecode(file("${path.module}/image/inputs.json")).snapshot
}

data "google_client_openid_userinfo" "operator" {}

locals {
  boot_disk_gb       = 1500
  abfs_cache_disk_gb = 1000
  min_quota_cpus     = 256
  min_quota_ssd_gb   = 10240
  concurrent_compute = {
    release_vm    = { cpus = 64, ssd_gb = local.boot_disk_gb }
    abfs_cache    = { cpus = 0, ssd_gb = local.abfs_cache_disk_gb }
    compiler_bake = { cpus = 32, ssd_gb = local.boot_disk_gb + data.google_compute_snapshot.pixel_input.disk_size_gb }
    signer_bake   = { cpus = 32, ssd_gb = local.boot_disk_gb + data.google_compute_snapshot.pixel_input.disk_size_gb }
  }
  quota_justification = "Alpha Pixel releases: one release VM, one compiler bake and one owner signer bake can run at once in ${local.region}."
}

resource "google_compute_disk" "abfs_cache" {
  project = local.project
  name    = "${local.name}-abfs-cache"
  zone    = local.zone
  type    = "pd-ssd"
  size    = local.abfs_cache_disk_gb
  labels = {
    purpose = "pixel-abfs-cache"
  }
  depends_on = [google_project_service.release]
}

import {
  to = google_cloud_quotas_quota_preference.cpus
  id = "projects/alpha-aosp-lab-20261024/locations/global/quotaPreferences/alpha-pixel-release-cpus-global"
}

import {
  to = google_cloud_quotas_quota_preference.ssd
  id = "projects/alpha-aosp-lab-20261024/locations/global/quotaPreferences/alpha-pixel-release-ssd-useast1"
}

resource "google_cloud_quotas_quota_preference" "cpus" {
  parent        = "projects/${local.project}"
  name          = "alpha-pixel-release-cpus-global"
  service       = "compute.googleapis.com"
  quota_id      = "CPUS-ALL-REGIONS-per-project"
  contact_email = data.google_client_openid_userinfo.operator.email
  justification = local.quota_justification
  depends_on    = [google_project_service.release]

  quota_config {
    preferred_value = max(local.min_quota_cpus, sum([for vm in values(local.concurrent_compute) : vm.cpus]))
  }
}

resource "google_cloud_quotas_quota_preference" "ssd" {
  parent        = "projects/${local.project}"
  name          = "alpha-pixel-release-ssd-useast1"
  service       = "compute.googleapis.com"
  quota_id      = "SSD-TOTAL-GB-per-project-region"
  dimensions    = { region = local.region }
  contact_email = data.google_client_openid_userinfo.operator.email
  justification = local.quota_justification
  depends_on    = [google_project_service.release]

  quota_config {
    preferred_value = max(local.min_quota_ssd_gb, sum([for vm in values(local.concurrent_compute) : vm.ssd_gb]))
  }
}

resource "google_compute_network" "release" {
  project                 = local.project
  name                    = local.name
  auto_create_subnetworks = false
  depends_on              = [google_project_service.release]
}

resource "google_compute_subnetwork" "release" {
  project                  = local.project
  name                     = local.name
  region                   = local.region
  network                  = google_compute_network.release.id
  ip_cidr_range            = local.subnet_cidr
  private_ip_google_access = true
}

resource "google_compute_network" "bake" {
  project                 = local.project
  name                    = local.bake
  auto_create_subnetworks = false
  depends_on              = [google_project_service.release]
}

resource "google_compute_subnetwork" "bake" {
  project       = local.project
  name          = local.bake
  region        = local.region
  network       = google_compute_network.bake.id
  ip_cidr_range = "10.209.1.0/28"
}

resource "google_compute_router" "bake" {
  project = local.project
  name    = local.bake
  region  = local.region
  network = google_compute_network.bake.id
}

resource "google_compute_router_nat" "bake" {
  project                            = local.project
  name                               = local.bake
  router                             = google_compute_router.bake.name
  region                             = local.region
  nat_ip_allocate_option             = "AUTO_ONLY"
  source_subnetwork_ip_ranges_to_nat = "ALL_SUBNETWORKS_ALL_IP_RANGES"
}

resource "google_compute_firewall" "iap_ssh" {
  project                 = local.project
  name                    = "${local.name}-iap-ssh"
  network                 = google_compute_network.release.id
  direction               = "INGRESS"
  source_ranges           = ["35.235.240.0/20"]
  target_service_accounts = [for guest in google_service_account.guest : guest.email]

  allow {
    protocol = "tcp"
    ports    = ["22"]
  }
}

data "google_iam_workload_identity_pool_provider" "app_release" {
  project                            = local.project
  workload_identity_pool_id          = "alpha-github-release"
  workload_identity_pool_provider_id = "github"
}

locals {
  app_release_condition = data.google_iam_workload_identity_pool_provider.app_release.attribute_condition
}

output "legacy_pilot_cutoff" {
  description = "Reviewed change to the app release provider, which is administered separately from the Pixel pool."
  value = {
    provider = data.google_iam_workload_identity_pool_provider.app_release.name
    current  = local.app_release_condition
    required = endswith(local.app_release_condition, " && ${local.pilot_cutoff}") ? local.app_release_condition : "(${local.app_release_condition}) && ${local.pilot_cutoff}"
  }
}

output "pixel_release" {
  description = "Private builder and signer parameters for the workflow."
  value = {
    project                    = local.project
    zone                       = local.zone
    artifact_bucket            = local.artifact_bucket
    instance_name_prefix       = "${local.name}-"
    subnet                     = google_compute_subnetwork.release.name
    bake_subnet                = google_compute_subnetwork.bake.name
    guest_ips                  = local.guest_ips
    workload_identity_provider = google_iam_workload_identity_pool_provider.github.name
    dispatcher_service_account = google_service_account.dispatch.email
    signer_dispatch_account    = google_service_account.sign_dispatch.email
    signer_image               = "alpha-pixel-signer-${local.signer_commit}"
    bake_service_account       = google_service_account.bake.email
    guest_service_accounts     = { for lane, account in google_service_account.guest : lane => account.email }
    abfs_cache_disk            = google_compute_disk.abfs_cache.name
  }
}
