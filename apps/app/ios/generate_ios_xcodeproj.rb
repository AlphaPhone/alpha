#!/usr/bin/env ruby
require 'xcodeproj'
require 'fileutils'
require 'pathname'

ROOT = File.expand_path(__dir__)
PROJECT_PATH = File.join(ROOT, 'AlphaPhone.xcodeproj')
PUBLIC_DIR = File.join(ROOT, 'public')
DIST_DIR = File.expand_path('../dist', ROOT)

def resolve_eliza_path(env_key, rel_in_eliza)
  override = ENV.fetch(env_key, '').strip
  return File.expand_path(override) unless override.empty?

  candidates = [
    File.expand_path("../../../.eliza/#{rel_in_eliza}", ROOT),
    File.expand_path("../../../../eliza/#{rel_in_eliza}", ROOT),
  ]
  candidates.find { |path| Dir.exist?(path) } || candidates.first
end

ELIZA_IOS_PKG = resolve_eliza_path('ELIZA_IOS_PKG_PATH', 'packages/os/ios')
EXT_DIR = resolve_eliza_path('ELIZA_SAFARI_EXT_PATH', 'packages/plugin-native-safari-extension/extension')

TEAM_ID = ENV.fetch('ELIZA_IOS_TEAM_ID', '').strip
raw_bundle_id = ENV.fetch('ALPHA_IOS_BUNDLE_ID', '').strip
raw_bundle_id = ENV.fetch('ELIZA_IOS_BUNDLE_ID', '').strip if raw_bundle_id.empty?
APP_BUNDLE_ID = raw_bundle_id.empty? ? 'ai.alphacompute.alphaphone' : raw_bundle_id
USE_APP_GROUPS = ENV['ELIZA_IOS_APP_GROUP_ENTITLEMENT'] == '1' && !TEAM_ID.empty?
USE_INCREASED_MEMORY_LIMIT = ENV['ELIZA_IOS_INCREASED_MEMORY_LIMIT'] == '1' && !TEAM_ID.empty?
raw_app_group = ENV.fetch('ELIZA_IOS_SHARED_APP_GROUP', '').strip
APP_GROUP_ID = raw_app_group.empty? ? "group.#{APP_BUNDLE_ID}" : raw_app_group
SIGN_IDENTITY = TEAM_ID.empty? ? '-' : 'Apple Development'

FileUtils.rm_rf(PROJECT_PATH)
FileUtils.rm_rf(PUBLIC_DIR)
raise "Missing built web bundle at #{DIST_DIR}. Run pnpm --filter @repo/app build first." unless Dir.exist?(DIST_DIR)
FileUtils.cp_r(DIST_DIR, PUBLIC_DIR)

project = Xcodeproj::Project.new(PROJECT_PATH)
project.root_object.attributes['LastSwiftUpdateCheck'] = '2720'
project.root_object.attributes['LastUpgradeCheck'] = '2720'

local_pkg_ref = project.new(Xcodeproj::Project::Object::XCLocalSwiftPackageReference)
local_pkg_ref.relative_path = Pathname.new(ELIZA_IOS_PKG).relative_path_from(Pathname.new(ROOT)).to_s
project.root_object.package_references << local_pkg_ref

def add_package_product(project, target, local_pkg_ref, product_name)
  dep = project.new(Xcodeproj::Project::Object::XCSwiftPackageProductDependency)
  dep.package = local_pkg_ref
  dep.product_name = product_name
  target.package_product_dependencies << dep
  build_file = project.new(Xcodeproj::Project::Object::PBXBuildFile)
  build_file.product_ref = dep
  target.frameworks_build_phase.files << build_file
end

def write_entitlements(rel_path, app_group_id: nil, increased_memory_limit: false)
  abs = File.join(ROOT, rel_path)
  FileUtils.mkdir_p(File.dirname(abs))
  entries = []
  if app_group_id
    entries << <<~XML.chomp
        <key>com.apple.security.application-groups</key>
        <array>
          <string>#{app_group_id}</string>
        </array>
    XML
  end
  if increased_memory_limit
    entries << <<~XML.chomp
        <key>com.apple.developer.kernel.increased-memory-limit</key>
        <true/>
    XML
  end
  File.write(abs, <<~XML)
    <?xml version="1.0" encoding="UTF-8"?>
    <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
    <plist version="1.0">
    <dict>
    #{entries.join("\n")}
    </dict>
    </plist>
  XML
end

def configure_settings(target, bundle_id:, app_group_id:, info_plist:, entitlements: nil, is_extension: false)
  target.build_configurations.each do |config|
    s = config.build_settings
    s['PRODUCT_BUNDLE_IDENTIFIER'] = bundle_id
    s['ELIZA_APP_GROUP_ID'] = app_group_id
    s['INFOPLIST_FILE'] = info_plist
    s['SWIFT_VERSION'] = '5.10'
    s['IPHONEOS_DEPLOYMENT_TARGET'] = '17.0'
    s['TARGETED_DEVICE_FAMILY'] = '1,2'
    s['GENERATE_INFOPLIST_FILE'] = 'NO'
    s['CODE_SIGN_STYLE'] = TEAM_ID.empty? ? 'Manual' : 'Automatic'
    s['CODE_SIGN_IDENTITY'] = SIGN_IDENTITY
    s['DEVELOPMENT_TEAM'] = TEAM_ID
    s['CURRENT_PROJECT_VERSION'] = '1'
    s['MARKETING_VERSION'] = '0.1.0'
    s['CODE_SIGN_ENTITLEMENTS'] = entitlements if entitlements
    if is_extension
      s['SKIP_INSTALL'] = 'YES'
      s['APPLICATION_EXTENSION_API_ONLY'] = 'YES'
    else
      s['LD_RUNPATH_SEARCH_PATHS'] = ['$(inherited)', '@executable_path/Frameworks']
      s['ASSETCATALOG_COMPILER_APPICON_NAME'] = 'AppIcon'
      s['ASSETCATALOG_COMPILER_GLOBAL_ACCENT_COLOR_NAME'] = 'AccentColor'
    end
  end
end

app_target = project.new_target(:application, 'AlphaPhone', :ios, '17.0')
app_group = project.main_group.new_group('AlphaPhone')
app_files = [
  app_group.new_file('AlphaPhone/AlphaPhoneApp.swift'),
  app_group.new_file('AlphaPhone/AlphaWebViewController.swift'),
]
app_target.add_file_references(app_files)
app_group.new_file('AlphaPhone/Info.plist')
assets_ref = app_group.new_file('AlphaPhone/Assets.xcassets')
app_target.add_resources([assets_ref])

app_ent = nil
if USE_APP_GROUPS || USE_INCREASED_MEMORY_LIMIT
  app_ent = 'AlphaPhone/AlphaPhone.entitlements'
  write_entitlements(
    app_ent,
    app_group_id: USE_APP_GROUPS ? APP_GROUP_ID : nil,
    increased_memory_limit: USE_INCREASED_MEMORY_LIMIT
  )
  app_group.new_file(app_ent)
else
  FileUtils.rm_f(File.join(ROOT, 'AlphaPhone/AlphaPhone.entitlements'))
end

public_ref = project.main_group.new_file('public')
public_ref.last_known_file_type = 'folder'
app_target.add_resources([public_ref])

configure_settings(
  app_target,
  bundle_id: APP_BUNDLE_ID,
  app_group_id: APP_GROUP_ID,
  info_plist: 'AlphaPhone/Info.plist',
  entitlements: app_ent,
  is_extension: false
)
['ElizaMemoryGraphCore', 'ElizaPhotoGraphCore', 'ElizaSafariExtensionCore', 'ElizaOSBridges', 'ElizaLocalInference', 'ElizaLocalVoice'].each do |prod|
  add_package_product(project, app_target, local_pkg_ref, prod)
end

ext_target = project.new_target(:app_extension, 'AlphaSafariExtension', :ios, '17.0')
ext_group = project.main_group.new_group('AlphaSafariExtension')
ext_swift = ext_group.new_file('AlphaSafariExtension/SafariWebExtensionHandler.swift')
ext_target.add_file_references([ext_swift])
ext_group.new_file('AlphaSafariExtension/Info.plist')

ext_ent = nil
if USE_APP_GROUPS
  ext_ent = 'AlphaSafariExtension/AlphaSafariExtension.entitlements'
  write_entitlements(ext_ent, app_group_id: APP_GROUP_ID, increased_memory_limit: false)
  ext_group.new_file(ext_ent)
else
  FileUtils.rm_f(File.join(ROOT, 'AlphaSafariExtension/AlphaSafariExtension.entitlements'))
end

ext_res_group = project.main_group.new_group('SharedSafariExtensionResources')
ext_res_files = Dir.glob(File.join(EXT_DIR, '*')).sort.map do |abs_path|
  rel = Pathname.new(abs_path).relative_path_from(Pathname.new(ROOT)).to_s
  ext_res_group.new_file(rel)
end
ext_target.add_resources(ext_res_files)

configure_settings(
  ext_target,
  bundle_id: "#{APP_BUNDLE_ID}.Extension",
  app_group_id: APP_GROUP_ID,
  info_plist: 'AlphaSafariExtension/Info.plist',
  entitlements: ext_ent,
  is_extension: true
)
['ElizaMemoryGraphCore', 'ElizaSafariExtensionCore'].each do |prod|
  add_package_product(project, ext_target, local_pkg_ref, prod)
end

app_target.add_dependency(ext_target)
embed_phase = app_target.new_copy_files_build_phase('Embed Foundation Extensions')
embed_phase.dst_subfolder_spec = '13'
embed_file = embed_phase.add_file_reference(ext_target.product_reference)
embed_file.settings = { 'ATTRIBUTES' => ['RemoveHeadersOnCopy'] }

scheme = Xcodeproj::XCScheme.new
scheme.add_build_target(app_target)
scheme.set_launch_target(app_target)
scheme.save_as(PROJECT_PATH, 'AlphaPhone', true)

project.save
puts "Generated #{PROJECT_PATH} (team=#{TEAM_ID.empty? ? 'ad-hoc' : TEAM_ID}, bundle=#{APP_BUNDLE_ID}, appGroup=#{APP_GROUP_ID}, entitlements=#{!app_ent.nil?}, appGroups=#{USE_APP_GROUPS}, increasedMemoryLimit=#{USE_INCREASED_MEMORY_LIMIT})"
