output "runtime_service_account_email" {
  value = google_service_account.runtime.email
}

output "temporal_invoker_email" {
  value = google_service_account.temporal_invoker.email
}

output "deploy_service_account_email" {
  value = google_service_account.deploy.email
}

output "workload_identity_provider" {
  value = google_iam_workload_identity_pool_provider.github_oidc.name
}

output "artifact_registry_url" {
  value = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.app.repository_id}"
}
