# Vault GCP Infrastructure (Terraform)

Declarative, zero-hardcoded-values Infrastructure as Code for provisioning a Vault backend environment on Google Cloud Platform (`us-west1` by default).

## What It Manages
- Required GCP service APIs (Cloud Run, AlloyDB, Secret Manager, Artifact Registry, Vertex AI, IAM, Cloud Trace, Billing Budgets)
- Artifact Registry Docker repo with automatic 2-tag cleanup policy
- Least-privilege `media-library-runtime` service account (used by Cloud Run API Service & Worker Pool)
- Secret Manager secret shells (populate secret versions out-of-band via `gcloud secrets versions add`)
- Temporal Cloud Serverless Worker Pool invoker service account & `serviceAccountTokenCreator` bindings
- Keyless GitHub Actions Workload Identity Federation (OIDC) pool, provider, and deployer service account
- Monthly GCP Billing Budget guardrail

## Usage
1. Copy `terraform.tfvars.example` to `production.tfvars` (gitignored via `*.tfvars`) and fill in your environment values.
2. Run:
   ```bash
   terraform -chdir=infra/terraform init
   terraform -chdir=infra/terraform plan -var-file=production.tfvars -out=tfplan
   terraform -chdir=infra/terraform apply tfplan
   ```
3. Copy the outputs into your GitHub Environment (`production`) secrets (`GCP_WORKLOAD_IDENTITY_PROVIDER`, `GCP_DEPLOY_SERVICE_ACCOUNT`, `GCP_PROJECT_ID`, `GCP_REGION`, `GCP_AR_REPO`, `GCP_IMAGE_NAME`, `GCP_API_SERVICE`, `GCP_WORKER_POOL`).
