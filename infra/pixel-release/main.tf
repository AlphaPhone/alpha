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

variable "image_name" {
  type        = string
  description = "Name of the reviewed, prepared Linux image in the Alpha release project."

  validation {
    condition     = can(regex("^[a-z]([-a-z0-9]{0,61}[a-z0-9])?$", var.image_name))
    error_message = "Use a Compute Engine image name."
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
  name            = "alpha-pixel-release"
  subnet_cidr     = "10.209.0.0/28"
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

data "google_compute_image" "release" {
  project    = local.project
  name       = var.image_name
  depends_on = [google_project_service.release]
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

output "github_release_environment_variables" {
  description = "Exact reviewed image identity to record as GitHub release environment variables."
  value = {
    PIXEL_RELEASE_IMAGE    = data.google_compute_image.release.self_link
    PIXEL_RELEASE_IMAGE_ID = tostring(data.google_compute_image.release.image_id)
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
    guest_ips                  = local.guest_ips
    workload_identity_provider = google_iam_workload_identity_pool_provider.github.name
    dispatcher_service_account = google_service_account.dispatch.email
    guest_service_accounts     = { for lane, account in google_service_account.guest : lane => account.email }
  }
}
