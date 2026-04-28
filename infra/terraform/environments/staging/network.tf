module "vpc" {
  source = "../../modules/vpc"

  environment = var.environment
  zone        = var.zone
  subnet_cidr = var.subnet_cidr
  labels      = local.labels
}
