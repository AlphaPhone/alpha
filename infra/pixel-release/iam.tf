locals {
  instance_path      = "projects/${local.project}/zones/${local.zone}/instances/${local.name}"
  disk_path          = "projects/${local.project}/zones/${local.zone}/disks/${local.name}"
  image_path         = "projects/${local.project}/global/images/alpha-pixel-builder-"
  bake_instance_path = "projects/${local.project}/zones/${local.zone}/instances/${local.bake}-"
  bake_disk_path     = "projects/${local.project}/zones/${local.zone}/disks/${local.bake}-"
  object_path        = "projects/_/buckets/${local.artifact_bucket}/objects"
  build_path         = "${local.object_path}/pixel-builds/"
  ota_path           = "${local.object_path}/signed/os-ota/"
  guest_files = {
    build = ["receipt.json", "target-files.zip", "physical-product.json", "enrollment.json"]
    sign  = ["receipt.json", "release-record.json", "signed-target-files.zip", "fastboot-image.zip", "avb_pkmd.bin"]
  }
  guest_objects = {
    for lane, files in local.guest_files : lane => format(
      "resource.name.startsWith('%s') && (%s)",
      local.build_path,
      join(" || ", [for file in files : "resource.name.endsWith('/${lane}/${file}')"]),
    )
  }
  qualification_files = {
    build = local.guest_files.build
    sign  = concat(local.guest_files.sign, ["ota.zip", "qualification-manifest.json"])
  }
  qualification_path = "projects/_/buckets/${google_storage_bucket.qualification.name}/objects/pixel-qualification/"
  qualification_objects = {
    for lane, files in local.qualification_files : lane => format(
      "resource.name.startsWith('%s') && (%s)",
      local.qualification_path,
      join(" || ", [for file in files : "resource.name.endsWith('/${lane}/${file}')"]),
    )
  }
  signer_outputs = {
    for scope, outputs in {
      production    = { prefix = local.build_path, lanes = local.guest_files }
      qualification = { prefix = local.qualification_path, lanes = local.qualification_files }
      } : scope => format(
      "resource.name.startsWith('%s') && (%s)",
      outputs.prefix,
      join(" || ", flatten([for lane, files in outputs.lanes : [
        for file in files : "resource.name.endsWith('/${lane}/${file}')"
      ]])),
    )
  }
  resolution_path = "projects/_/buckets/${google_storage_bucket.qualification.name}/objects/owner-resolutions"
  resolution_objects = {
    requests   = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.resolution_path}/requests/') && resource.name.endsWith('.txt')"
    signatures = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.resolution_path}/signatures/') && resource.name.endsWith('.sig')"
  }
  delivered_objects    = "resource.name.startsWith('${local.object_path}/delivered/') && resource.name.endsWith('.apk')"
  staged_product       = "resource.name.startsWith('${local.build_path}') && resource.name.endsWith('/build/physical-product.json')"
  ota_objects          = "resource.name.startsWith('${local.ota_path}') && resource.name.endsWith('/ota.zip')"
  bridge_registry      = jsondecode(file("${path.module}/../../apps/app/aosp/pixel10a-bridge-sources.json"))
  bridge_root          = "${local.object_path}/private/pixel-bridges"
  retained_bridge_path = "${local.bridge_root}/${local.bridge_registry.retainedPair.source}/${local.bridge_registry.retainedPair.target}/"
  bridge_leaves        = ["incremental.zip", "incremental.json", "verification.json"]
  bridge_files         = join(" || ", [for file in local.bridge_leaves : "resource.name.endsWith('/${file}')"])
  bridge_sources       = { for release in local.bridge_registry.sources : release.targetFiles.sha256 => release.targetFiles }
  field_bridge_pairs = { for pair in flatten([for target in local.bridge_registry.fieldTargets : [
    for source in target.sources : { source = local.bridge_sources[source].sha256, target = target.targetFiles.sha256, publication = target.publication }
  ]]) : "${pair.source}/${pair.target}" => pair }
  bridge_pairs = merge(local.field_bridge_pairs, { historical = {
    source = local.bridge_sources[local.bridge_registry.retainedPair.source].sha256
    target = local.bridge_sources[local.bridge_registry.retainedPair.target].sha256
  } })
  bridge_outputs = { for key, pair in local.bridge_pairs : key => join(" && ", [
    "resource.type == 'storage.googleapis.com/Object'",
    "resource.name.startsWith('${local.bridge_root}/${pair.source}/${pair.target}/')",
    "resource.name.extract('/${pair.source}/${pair.target}/{attempt}/') != ''",
    "(${join(" || ", [for file in local.bridge_leaves : "resource.name.extract('/${pair.source}/${pair.target}/{tail}').extract('/{file}') == '${file}'"])})",
  ]) }
  updater_outputs = {
    sign = {
      bucket    = data.google_storage_bucket.artifacts.name
      condition = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.build_path}') && resource.name.endsWith('/sign/system-updater.apk')"
    }
    qa-sign = {
      bucket    = google_storage_bucket.qualification.name
      condition = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.qualification_path}') && resource.name.endsWith('/sign/system-updater.apk')"
    }
  }
  guest_read_objects = {
    qa-build = [local.delivered_objects]
    build    = [local.delivered_objects, local.guest_objects.build]
    sign     = [local.signer_outputs.production, local.ota_objects]
  }
  guest_write_objects = {
    build = [local.guest_objects.build]
    sign  = [local.guest_objects.sign, local.ota_objects]
  }
}

resource "google_service_account" "dispatch" {
  project      = local.project
  account_id   = "alpha-pixel-dispatch"
  display_name = "Alpha Pixel release workflow"
  depends_on   = [google_project_service.release]
}

resource "google_service_account" "sign_dispatch" {
  project      = local.project
  account_id   = "alpha-pixel-sign-dispatch"
  display_name = "Alpha independently enrolled Pixel signer dispatch"
  depends_on   = [google_project_service.release]
}

resource "google_service_account" "guest" {
  for_each = toset(["build", "sign", "qa-build", "qa-sign"])

  project      = local.project
  account_id   = "alpha-pixel-${each.key}"
  display_name = "Alpha Pixel release ${each.key} VM"
  depends_on   = [google_project_service.release]
}

resource "google_iam_workload_identity_pool" "release" {
  project                   = local.project
  workload_identity_pool_id = local.name
  display_name              = "Alpha Pixel releases"
  depends_on                = [google_project_service.release]
}

resource "google_iam_workload_identity_pool_provider" "github" {
  project                            = local.project
  workload_identity_pool_id          = google_iam_workload_identity_pool.release.workload_identity_pool_id
  workload_identity_pool_provider_id = "github-main"
  display_name                       = "Protected main Pixel workflow"

  attribute_mapping = {
    "google.subject"          = "assertion.sub"
    "attribute.repository_id" = "assertion.repository_id"
  }
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${local.repository_id}'",
    "assertion.repository_owner_id == '${local.owner_id}'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.environment == 'pixel-build'",
    "assertion.workflow_ref == '${local.workflow_ref}'",
    "int(assertion.run_number) > ${local.last_legacy_run.pixel}",
    "assertion.event_name == 'workflow_dispatch'",
  ])

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "github_dispatch" {
  service_account_id = google_service_account.dispatch.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.release.name}/attribute.repository_id/${local.repository_id}"
  depends_on         = [google_iam_workload_identity_pool_provider.github]
}

resource "google_iam_workload_identity_pool_provider" "signer" {
  project                            = local.project
  workload_identity_pool_id          = google_iam_workload_identity_pool.release.workload_identity_pool_id
  workload_identity_pool_provider_id = "github-signer"
  display_name                       = "Immutable Alpha Pixel signer"

  attribute_mapping = {
    "google.subject"             = "assertion.sub"
    "attribute.pixel_signer_sha" = "assertion.job_workflow_sha"
  }
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${local.repository_id}'",
    "assertion.repository_owner_id == '${local.owner_id}'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.event_name == 'workflow_dispatch'",
    "assertion.environment == 'release'",
    "assertion.workflow_ref == '${local.workflow_ref}'",
    "int(assertion.run_number) > ${local.last_legacy_run.pixel}",
    "assertion.job_workflow_ref == 'AlphaPhone/alpha/.github/workflows/pixel-sign.yml@${local.signer_commit}'",
    "assertion.job_workflow_sha == '${local.signer_commit}'",
  ])

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "github_sign_dispatch" {
  service_account_id = google_service_account.sign_dispatch.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.release.name}/attribute.pixel_signer_sha/${local.signer_commit}"
  depends_on         = [google_iam_workload_identity_pool_provider.signer]
}

resource "google_service_account_iam_member" "dispatch_act_as" {
  for_each = google_service_account.guest

  service_account_id = each.value.name
  role               = "roles/iam.serviceAccountUser"
  member             = endswith(each.key, "sign") ? google_service_account.sign_dispatch.member : google_service_account.dispatch.member
}

resource "google_project_iam_custom_role" "dispatch_compute" {
  project     = local.project
  role_id     = "alphaPixelDispatchCompute"
  title       = "Alpha Pixel dispatch compute"
  description = "Dispatch release VMs and inspect their boot disks and SSH identity."
  permissions = [
    "compute.disks.create",
    "compute.disks.get",
    "compute.instances.create",
    "compute.instances.delete",
    "compute.instances.get",
    "compute.instances.getGuestAttributes",
    "compute.instances.osAdminLogin",
    "compute.instances.osLogin",
    "compute.instances.setMetadata",
    "compute.instances.setServiceAccount",
    "compute.machineTypes.get",
    "compute.projects.get",
    "compute.zoneOperations.get",
    "compute.zones.get",
    "resourcemanager.projects.get",
  ]
}

resource "google_project_iam_member" "dispatch_compute" {
  for_each = local.dispatchers
  project  = local.project
  role     = google_project_iam_custom_role.dispatch_compute.name
  member   = each.value

  condition {
    title       = "alpha_pixel_release_${each.key}_compute"
    description = "Release instance and boot disk names plus project-level creation and operation checks."
    expression  = <<-CEL
      (resource.type == 'compute.googleapis.com/Instance' && resource.name.startsWith('${local.instance_path}-${each.key}-')) ||
      (resource.type == 'compute.googleapis.com/Disk' && resource.name.startsWith('${local.disk_path}-${each.key}-')) ||
      (resource.type != 'compute.googleapis.com/Instance' && resource.type != 'compute.googleapis.com/Disk')
    CEL
  }
}

resource "google_project_iam_custom_role" "dispatch_abfs_cache" {
  project     = local.project
  role_id     = "alphaPixelAbfsCacheDisk"
  title       = "Alpha Pixel ABFS cache disk"
  description = "Attach the dedicated persistent ABFS cache disk to compiler VMs only."
  permissions = [
    "compute.disks.get",
    "compute.disks.use",
  ]
}

resource "google_project_iam_member" "dispatch_abfs_cache" {
  project = local.project
  role    = google_project_iam_custom_role.dispatch_abfs_cache.name
  member  = google_service_account.dispatch.member

  condition {
    title       = "alpha_pixel_build_abfs_cache_disk"
    description = "Allow only the compiler dispatcher to attach the single persistent ABFS cache disk."
    expression  = "resource.type == 'compute.googleapis.com/Disk' && resource.name == 'projects/${local.project}/zones/${local.zone}/disks/${google_compute_disk.abfs_cache.name}'"
  }
}

resource "google_project_iam_custom_role" "dispatch_subnet" {
  project     = local.project
  role_id     = "alphaPixelDispatchSubnet"
  title       = "Alpha Pixel dispatch subnet"
  description = "Use the private release subnet without external IP addresses."
  permissions = ["compute.subnetworks.get", "compute.subnetworks.use"]
}

resource "google_compute_subnetwork_iam_member" "dispatch_subnet" {
  for_each   = local.dispatchers
  project    = local.project
  region     = local.region
  subnetwork = google_compute_subnetwork.release.name
  role       = google_project_iam_custom_role.dispatch_subnet.name
  member     = each.value
}

resource "google_project_iam_member" "dispatch_image" {
  project = local.project
  role    = "roles/compute.imageUser"
  member  = google_service_account.dispatch.member

  condition {
    title       = "alpha_pixel_host_images"
    description = "Boot only the Pixel host images that the main pixel-host workflow bakes."
    expression  = "resource.type == 'compute.googleapis.com/Image' && resource.name.startsWith('${local.image_path}')"
  }
}

resource "google_project_iam_member" "signer_image" {
  project = local.project
  role    = "roles/compute.imageUser"
  member  = google_service_account.sign_dispatch.member

  condition {
    title       = "alpha_pixel_owner_enrolled_signer"
    description = "Boot only the separately owner-created image for the exact enrolled signer software."
    expression  = "resource.type == 'compute.googleapis.com/Image' && resource.name == 'projects/${local.project}/global/images/alpha-pixel-signer-${local.signer_commit}'"
  }
}

resource "google_service_account" "bake" {
  project      = local.project
  account_id   = local.bake
  display_name = "Alpha Pixel host image bake"
  depends_on   = [google_project_service.release]
}

resource "google_iam_workload_identity_pool_provider" "host" {
  project                            = local.project
  workload_identity_pool_id          = google_iam_workload_identity_pool.release.workload_identity_pool_id
  workload_identity_pool_provider_id = "github-host"
  display_name                       = "Protected main Pixel host bake"

  attribute_mapping = {
    "google.subject"         = "assertion.sub"
    "attribute.host_repo_id" = "assertion.repository_id"
  }
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${local.repository_id}'",
    "assertion.repository_owner_id == '${local.owner_id}'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.environment == 'pixel-build'",
    "((assertion.workflow_ref == '${local.host_workflow}' && int(assertion.run_number) > ${local.last_legacy_run.host}) || (assertion.workflow_ref == '${local.workflow_ref}' && int(assertion.run_number) > ${local.last_legacy_run.pixel} && 'job_workflow_ref' in assertion && assertion.job_workflow_ref == '${local.host_workflow}'))",
    "assertion.event_name in ['push', 'workflow_dispatch']",
  ])

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "github_bake" {
  service_account_id = google_service_account.bake.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.release.name}/attribute.host_repo_id/${local.repository_id}"
}

resource "google_project_iam_custom_role" "bake_compute" {
  project     = local.project
  role_id     = "alphaPixelHostBake"
  title       = "Alpha Pixel host bake"
  description = "Bake Pixel host images from the reviewed input snapshot on credential-free VMs, and prune old ones."
  permissions = [
    "compute.disks.create",
    "compute.disks.delete",
    "compute.disks.get",
    "compute.disks.setLabels",
    "compute.disks.use",
    "compute.disks.useReadOnly",
    "compute.globalOperations.get",
    "compute.images.create",
    "compute.images.get",
    "compute.images.getFromFamily",
    "compute.images.list",
    "compute.images.setLabels",
    "compute.images.useReadOnly",
    "compute.instances.create",
    "compute.instances.delete",
    "compute.instances.get",
    "compute.instances.getGuestAttributes",
    "compute.instances.getSerialPortOutput",
    "compute.instances.setLabels",
    "compute.instances.setMetadata",
    "compute.instances.stop",
    "compute.machineTypes.get",
    "compute.projects.get",
    "compute.snapshots.get",
    "compute.snapshots.list",
    "compute.snapshots.useReadOnly",
    "compute.zoneOperations.get",
    "compute.zones.get",
    "resourcemanager.projects.get",
  ]
}

resource "google_project_iam_member" "bake_compute" {
  project = local.project
  role    = google_project_iam_custom_role.bake_compute.name
  member  = google_service_account.bake.member

  condition {
    title       = "alpha_pixel_host_bake"
    description = "Bake instance, disk and host image names plus project-level checks."
    expression  = <<-CEL
      (resource.type == 'compute.googleapis.com/Instance' && resource.name.startsWith('${local.bake_instance_path}')) ||
      (resource.type == 'compute.googleapis.com/Disk' && resource.name.startsWith('${local.bake_disk_path}')) ||
      (resource.type == 'compute.googleapis.com/Image' && resource.name.startsWith('${local.image_path}')) ||
      (resource.type != 'compute.googleapis.com/Instance' && resource.type != 'compute.googleapis.com/Disk' && resource.type != 'compute.googleapis.com/Image')
    CEL
  }
}

resource "google_project_iam_custom_role" "prune_builder" {
  project     = local.project
  role_id     = "alphaPixelPruneBuilder"
  title       = "Remove expired Alpha Pixel compiler images"
  permissions = ["compute.images.delete"]
}

resource "google_project_iam_member" "prune_builder" {
  project = local.project
  role    = google_project_iam_custom_role.prune_builder.name
  member  = google_service_account.bake.member

  condition {
    title      = "alpha_pixel_builder_image_retention"
    expression = "resource.type == 'compute.googleapis.com/Image' && resource.name.startsWith('${local.image_path}')"
  }
}

resource "google_compute_subnetwork_iam_member" "bake_subnet" {
  project    = local.project
  region     = local.region
  subnetwork = google_compute_subnetwork.bake.name
  role       = google_project_iam_custom_role.dispatch_subnet.name
  member     = google_service_account.bake.member
}

resource "google_project_iam_member" "dispatch_iap" {
  for_each = local.dispatchers
  project  = local.project
  role     = "roles/iap.tunnelResourceAccessor"
  member   = each.value

  condition {
    title       = "alpha_pixel_release_${each.key}_iap"
    description = "SSH only to this release role's private VM address."
    expression  = "destination.port == 22 && destination.ip == '${local.guest_ips[each.key]}'"
  }
}

resource "google_project_iam_custom_role" "read_object" {
  project     = local.project
  role_id     = "alphaPixelReadObject"
  title       = "Alpha Pixel read artifact"
  permissions = ["storage.objects.get"]
}

resource "google_project_iam_custom_role" "create_object" {
  project     = local.project
  role_id     = "alphaPixelCreateObject"
  title       = "Alpha Pixel create artifact"
  permissions = ["storage.objects.create"]
}

data "google_storage_bucket" "artifacts" {
  name = local.artifact_bucket

  lifecycle {
    postcondition {
      condition     = self.uniform_bucket_level_access
      error_message = "Enable uniform bucket-level access on ${local.artifact_bucket}: its IAM bindings here carry conditions, which need it."
    }
  }
}

resource "google_storage_bucket_iam_member" "guest_read_objects" {
  for_each = local.guest_read_objects

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest[each.key].member

  condition {
    title       = "alpha_pixel_${each.key}_read_objects"
    description = "Read approved artifact paths by exact name and generation."
    expression  = "resource.type == 'storage.googleapis.com/Object' && ((${join(") || (", each.value)}))"
  }
}

resource "google_storage_bucket_iam_member" "guest_create_objects" {
  for_each = local.guest_write_objects

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.create_object.name
  member = google_service_account.guest[each.key].member

  condition {
    title       = "alpha_pixel_${each.key}_create_objects"
    description = "Create release artifacts in the paths owned by this VM."
    expression  = "resource.type == 'storage.googleapis.com/Object' && ((${join(") || (", each.value)}))"
  }
}

resource "google_storage_bucket_iam_member" "qa_read_objects" {
  for_each = var.qa_readers

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = each.value

  condition {
    title       = "alpha_pixel_qa_read_objects"
    description = "Read named launcher APKs, staging records and signed Pixel hardware qualification artifacts."
    expression  = "resource.type == 'storage.googleapis.com/Object' && ((${join(") || (", [local.delivered_objects, local.staged_product, local.guest_objects.sign, local.ota_objects])}))"
  }
}

resource "google_storage_bucket_iam_member" "sign_create_bridge" {
  for_each = local.bridge_outputs

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.create_object.name
  member = google_service_account.guest["sign"].member

  condition {
    title       = "alpha_pixel_sign_create_bridge_${substr(sha256(each.key), 0, 16)}"
    description = "Create the signed incremental and its two receipts for the reviewed release pair."
    expression  = each.value
  }
}

resource "google_storage_bucket_iam_member" "sign_read_bridge" {
  for_each = local.field_bridge_pairs

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest["sign"].member

  condition {
    title       = "alpha_pixel_sign_read_field_bridge_${substr(sha256(each.key), 0, 16)}"
    description = "Read this field incremental, its two receipts and its three pinned stable publication records."
    expression = join(" || ", [local.bridge_outputs[each.key], format("resource.type == 'storage.googleapis.com/Object' && (%s)", join(" || ", [
      for kind, ref in each.value.publication : "resource.name == '${local.object_path}/${ref.object}'"
    ]))])
  }

  lifecycle {
    precondition {
      condition = toset(keys(each.value.publication)) == toset(["parent", "next", "published"]) && alltrue([
        for kind, ref in each.value.publication : ref.bucket == data.google_storage_bucket.artifacts.name && can(regex("^pixel-stable-publications/v1/${kind}/([0-9a-f]{64}|genesis)\\.json$", ref.object)) && can(regex("^[1-9][0-9]*$", ref.generation)) && can(regex("^[0-9a-f]{64}$", ref.sha256))
      ])
      error_message = "The field signer reads only pinned parent, next and published records from the production publication ledger."
    }
  }
}

resource "google_storage_bucket_iam_member" "qa_read_bridge" {
  for_each = { for entry in setproduct(var.qa_readers, keys(local.bridge_outputs)) : "${entry[0]}/${entry[1]}" => entry }

  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = each.value[0]

  condition {
    title       = "alpha_pixel_qa_read_bridge_${substr(sha256(each.value[1]), 0, 16)}"
    description = "Read the signed incremental and its two receipts for the reviewed release pair."
    expression  = local.bridge_outputs[each.value[1]]
  }
}

resource "google_storage_bucket_iam_member" "signer_read_updater" {
  for_each = local.updater_outputs

  bucket = each.value.bucket
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest[each.key].member

  condition {
    title      = "${each.key}_read_signed_system_updater"
    expression = each.value.condition
  }
}

resource "google_storage_bucket_iam_member" "signer_create_updater" {
  for_each = local.updater_outputs

  bucket = each.value.bucket
  role   = google_project_iam_custom_role.create_object.name
  member = google_service_account.guest[each.key].member

  condition {
    title      = "${each.key}_create_signed_system_updater"
    expression = each.value.condition
  }
}

resource "google_storage_bucket_iam_member" "qa_read_updater" {
  for_each = merge(
    { for reader in var.qa_readers : "sign/${reader}" => { lane = "sign", reader = reader } },
    { for reader in var.qualification_readers : "qa-sign/${reader}" => { lane = "qa-sign", reader = reader } },
  )

  bucket = local.updater_outputs[each.value.lane].bucket
  role   = google_project_iam_custom_role.read_object.name
  member = each.value.reader

  condition {
    title      = "${each.value.lane}_operator_read_signed_system_updater"
    expression = local.updater_outputs[each.value.lane].condition
  }
}

resource "google_service_account" "publisher" {
  project      = local.project
  account_id   = "alpha-pixel-publish"
  display_name = "Alpha Pixel download publisher"
  depends_on   = [google_project_service.release]
}

resource "google_iam_workload_identity_pool_provider" "publisher" {
  project                            = local.project
  workload_identity_pool_id          = google_iam_workload_identity_pool.release.workload_identity_pool_id
  workload_identity_pool_provider_id = "github-publish"
  display_name                       = "Protected Pixel publication"

  attribute_mapping = {
    "google.subject"            = "assertion.sub"
    "attribute.publish_repo_id" = "assertion.repository_id"
  }
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${local.repository_id}'",
    "assertion.repository_owner_id == '${local.owner_id}'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.environment == 'release'",
    "assertion.event_name == 'workflow_dispatch'",
    "assertion.workflow_ref == 'AlphaPhone/alpha/.github/workflows/release-os-ota-publish.yml@refs/heads/main'",
    "int(assertion.run_number) > ${local.last_legacy_run.publish}",
  ])

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "publisher_identity" {
  service_account_id = google_service_account.publisher.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.release.name}/attribute.publish_repo_id/${local.repository_id}"
  depends_on         = [google_iam_workload_identity_pool_provider.publisher]
}

resource "google_storage_bucket_iam_member" "publisher_downloads" {
  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.publisher.member

  condition {
    title       = "read_production_pixel_downloads"
    description = "Read the approved launcher, signed OTA, fastboot image, AVB key and signed release record."
    expression = join(" ", [
      "resource.type == 'storage.googleapis.com/Object' &&",
      "((${local.delivered_objects}) || (${local.ota_objects}) ||",
      "(resource.name.startsWith('${local.build_path}') &&",
      "(resource.name.endsWith('/sign/fastboot-image.zip') || resource.name.endsWith('/sign/avb_pkmd.bin') || resource.name.endsWith('/sign/release-record.json'))))",
    ])
  }
}

resource "google_storage_bucket_iam_member" "publisher_enrollment_receipts" {
  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.publisher.member

  condition {
    title       = "read_production_pixel_enrollment_receipts"
    description = "Verify the applied fleet enrollment receipt for the approved Pixel build."
    expression  = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.build_path}') && resource.name.endsWith('/build/enrollment.json')"
  }
}

resource "google_project_iam_custom_role" "stable_publication_receipts" {
  project     = local.project
  role_id     = "alphaPixelStableHistory"
  title       = "Alpha Pixel stable publication history"
  permissions = ["storage.objects.create", "storage.objects.get"]
}

resource "google_storage_bucket_iam_member" "publisher_history" {
  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.stable_publication_receipts.name
  member = google_service_account.publisher.member

  condition {
    title = "append_stable_pixel_publication_receipts"
    expression = join(" ", [
      "resource.type == 'storage.googleapis.com/Object' &&",
      "resource.name.startsWith('${local.object_path}/pixel-stable-publications/v1/') && resource.name.endsWith('.json')",
    ])
  }
}

resource "google_storage_bucket" "qualification" {
  project                     = local.project
  name                        = "${local.project}-pixel-qualification"
  location                    = local.region
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"

  versioning {
    enabled = true
  }
}

resource "google_storage_bucket_iam_member" "qualification_create" {
  for_each = local.qualification_objects

  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.create_object.name
  member = google_service_account.guest["qa-${each.key}"].member

  condition {
    title      = "create_qualification_${each.key}_outputs"
    expression = "resource.type == 'storage.googleapis.com/Object' && (${each.value})"
  }
}

resource "google_storage_bucket_iam_member" "qualification_read" {
  for_each = {
    build = [local.qualification_objects.build]
    sign  = [local.signer_outputs.qualification]
  }

  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest["qa-${each.key}"].member

  condition {
    title      = "read_qualification_${each.key}_inputs"
    expression = "resource.type == 'storage.googleapis.com/Object' && ((${join(") || (", each.value)}))"
  }
}

resource "google_storage_bucket_iam_member" "historical_bridge_qualification_reader" {
  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest["qa-sign"].member

  condition {
    title = "read_retained_v1508_to_v1532_evidence"
    expression = join(" && ", [
      "resource.type == 'storage.googleapis.com/Object'",
      format("(resource.name == '%s48471311755/1/sign/fastboot-image.zip' || (resource.name.startsWith('%s') && resource.name.endsWith('/sign/receipt.json')) || (resource.name.startsWith('%s') && (%s)))",
      local.build_path, local.build_path, local.retained_bridge_path, local.bridge_files),
    ])
  }
}

resource "google_storage_bucket_iam_member" "historical_bridge_enrollment_reader" {
  bucket = data.google_storage_bucket.artifacts.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest["sign"].member

  condition {
    title      = "read_retained_v1508_to_v1532_bridge_for_enrollment"
    expression = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${local.retained_bridge_path}') && (${local.bridge_files})"
  }
}

resource "google_storage_bucket_iam_member" "historical_full_drill_enrollment_reader" {
  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.read_object.name
  member = google_service_account.guest["sign"].member

  condition {
    title = "read_protected_qualification_full_drill_evidence"
    expression = format("resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('%s') && (%s)", local.qualification_path,
    join(" || ", [for file in ["sign/receipt.json", "sign/release-record.json", "sign/ota.zip", "build/receipt.json", "build/enrollment.json"] : "resource.name.endsWith('/${file}')"]))
  }
}

resource "google_storage_bucket_iam_member" "qualification_operator" {
  for_each = var.qualification_readers

  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.read_object.name
  member = each.value

  condition {
    title      = "read_signed_spare_qualification_objects"
    expression = "resource.type == 'storage.googleapis.com/Object' && (${local.qualification_objects.sign})"
  }
}

locals {
  recovery_compilers = {
    build    = { bucket = data.google_storage_bucket.artifacts.name, prefix = local.build_path, readers = var.qa_readers }
    qa-build = { bucket = google_storage_bucket.qualification.name, prefix = local.qualification_path, readers = var.qualification_readers }
  }
  recovery_evidence = {
    for compiler, scope in local.recovery_compilers : compiler => join(" ", [
      "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('${scope.prefix}') &&",
      "(resource.name.endsWith('/build/recovery/update_engine_sideload.symbols') || resource.name.endsWith('/build/recovery/postinstall_runner_action.cc'))",
    ])
  }
  recovery_readers = merge([for compiler, scope in local.recovery_compilers : merge(
    { "${compiler}/compiler" = { compiler = compiler, member = google_service_account.guest[compiler].member } },
    { for reader in scope.readers : "${compiler}/${reader}" => { compiler = compiler, member = reader } },
  )]...)
}

resource "google_storage_bucket_iam_member" "recovery_evidence_create" {
  for_each = local.recovery_compilers

  bucket = each.value.bucket
  role   = google_project_iam_custom_role.create_object.name
  member = google_service_account.guest[each.key].member

  condition {
    title      = "create_pixel_recovery_compiler_evidence"
    expression = local.recovery_evidence[each.key]
  }
}

resource "google_storage_bucket_iam_member" "recovery_evidence_read" {
  for_each = local.recovery_readers

  bucket = local.recovery_compilers[each.value.compiler].bucket
  role   = google_project_iam_custom_role.read_object.name
  member = each.value.member

  condition {
    title      = "read_pixel_recovery_compiler_evidence"
    expression = local.recovery_evidence[each.value.compiler]
  }
}

resource "google_service_account" "resolution" {
  project      = local.project
  account_id   = "alpha-pixel-resolution"
  display_name = "Alpha Pixel owner decision workflow"
  depends_on   = [google_project_service.release]
}

resource "google_iam_workload_identity_pool_provider" "resolution" {
  project                            = local.project
  workload_identity_pool_id          = google_iam_workload_identity_pool.release.workload_identity_pool_id
  workload_identity_pool_provider_id = "github-resolution"
  display_name                       = "Protected Pixel owner decisions"

  attribute_mapping = {
    "google.subject"               = "assertion.sub"
    "attribute.resolution_repo_id" = "assertion.repository_id"
  }
  attribute_condition = join(" && ", [
    "assertion.repository_id == '${local.repository_id}'",
    "assertion.repository_owner_id == '${local.owner_id}'",
    "assertion.environment == 'release'",
    "assertion.event_name == 'workflow_dispatch'",
    "assertion.ref == 'refs/heads/main'",
    "assertion.workflow_ref == 'AlphaPhone/alpha/.github/workflows/release-pixel-resolution.yml@refs/heads/main'",
  ])

  oidc {
    issuer_uri = "https://token.actions.githubusercontent.com"
  }
}

resource "google_service_account_iam_member" "resolution_identity" {
  service_account_id = google_service_account.resolution.name
  role               = "roles/iam.workloadIdentityUser"
  member             = "principalSet://iam.googleapis.com/${google_iam_workload_identity_pool.release.name}/attribute.resolution_repo_id/${local.repository_id}"
  depends_on         = [google_iam_workload_identity_pool_provider.resolution]
}

resource "google_storage_bucket_iam_member" "resolution_workflow" {
  for_each = {
    requests   = google_project_iam_custom_role.read_object.name
    signatures = google_project_iam_custom_role.create_object.name
  }

  bucket = google_storage_bucket.qualification.name
  role   = each.value
  member = google_service_account.resolution.member

  condition {
    title      = "pixel_owner_workflow_${each.key}"
    expression = local.resolution_objects[each.key]
  }
}

resource "google_storage_bucket_iam_member" "resolution_submitter" {
  for_each = var.resolution_operators

  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.create_object.name
  member = each.value

  condition {
    title      = "submit_private_phone_challenge"
    expression = local.resolution_objects.requests
  }
}

resource "google_storage_bucket_iam_member" "resolution_operator_read" {
  for_each = var.resolution_operators

  bucket = google_storage_bucket.qualification.name
  role   = google_project_iam_custom_role.read_object.name
  member = each.value

  condition {
    title      = "read_private_owner_decisions"
    expression = "(${local.resolution_objects.requests}) || (${local.resolution_objects.signatures})"
  }
}

moved {
  from = google_project_iam_member.dispatch_compute
  to   = google_project_iam_member.dispatch_compute["build"]
}

moved {
  from = google_project_iam_member.dispatch_iap
  to   = google_project_iam_member.dispatch_iap["build"]
}

moved {
  from = google_compute_subnetwork_iam_member.dispatch_subnet
  to   = google_compute_subnetwork_iam_member.dispatch_subnet["build"]
}
