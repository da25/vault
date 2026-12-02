variable "project_id" {
  description = "Target GCP project ID."
  type        = string
}

variable "project_number" {
  description = "Target GCP project number (used for WIF principalSet and billing budget scope)."
  type        = string
}

variable "region" {
  description = "Single GCP region for Cloud Run, Artifact Registry, and AlloyDB Express."
  type        = string
  default     = "us-west1"
}

variable "billing_account_id" {
  description = "GCP billing account ID for the monthly budget guardrail."
  type        = string
}

variable "budget_amount" {
  description = "Monthly budget alert threshold amount (in billing account currency)."
  type        = string
  default     = "200"
}

variable "budget_currency" {
  description = "ISO-4217 currency code for the billing budget guardrail."
  type        = string
  default     = "INR"
}

variable "github_repo" {
  description = "GitHub repository in owner/repo format authorized to deploy via OIDC."
  type        = string
}

variable "artifact_registry_repo" {
  description = "Artifact Registry Docker repository ID."
  type        = string
  default     = "media-library"
}

variable "runtime_sa_id" {
  description = "Account ID for the least-privilege Cloud Run runtime service account."
  type        = string
  default     = "media-library-runtime"
}

variable "deploy_sa_id" {
  description = "Account ID for the GitHub Actions keyless deploy service account."
  type        = string
  default     = "github-actions-deploy"
}

variable "temporal_invoker_sa_id" {
  description = "Account ID for the Temporal Cloud Serverless Worker Pool invoker SA."
  type        = string
  default     = "temporal-worker-pool-invoker"
}

variable "temporal_impersonator_emails" {
  description = "Temporal Cloud impersonator service account emails from Workers -> Access."
  type        = list(string)
}

variable "secret_names" {
  description = "Secret Manager secret IDs mounted by Cloud Run (values managed out-of-band)."
  type        = list(string)
  default = [
    "connection-encryption-key",
    "tmdb-api-key",
    "fanart-api-key",
    "google-client-secret",
    "temporal-api-key",
    "openai-api-key",
  ]
}
