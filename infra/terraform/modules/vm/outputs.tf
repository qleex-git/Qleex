output "instance_id" {
  description = "Compute instance ID."
  value       = yandex_compute_instance.this.id
}

output "internal_ip" {
  description = "Private IP — for VPC-internal references (PG/Redis SGs key off this VM's SG, not its IP)."
  value       = yandex_compute_instance.this.network_interface[0].ip_address
}

output "external_ip" {
  description = "Public IP — point DNS A records here."
  value       = yandex_compute_instance.this.network_interface[0].nat_ip_address
}

output "service_account_id" {
  description = "VM service account ID — useful for cross-module IAM grants."
  value       = yandex_iam_service_account.vm.id
}

output "service_account_email" {
  description = "Bound to lockbox.payloadViewer + monitoring.editor + logging.writer at the folder level."
  value       = "${yandex_iam_service_account.vm.id}@iam"
}

output "security_group_id" {
  description = "VM security group ID — feed to pg/redis modules so they whitelist this SG."
  value       = yandex_vpc_security_group.this.id
}
