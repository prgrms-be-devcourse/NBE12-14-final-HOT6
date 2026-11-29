output "server_ip" {
  description = "서버의 탄력적 IP"
  value       = data.aws_eip.main.public_ip
}

output "ssm_command" {
  description = "서버 접속(SSH 22번은 닫혀 있다). 운영 역할 프로필로 SSM 세션을 연다"
  value       = "aws ssm start-session --target ${aws_instance.web.id} --profile devcos-ops"
}

output "ecr_registry" {
  description = "서버 .env 의 ECR_REGISTRY 에 쓰는 ECR 주소(계정 번호가 들어 있으므로 저장소에 올리지 않는다)"
  value       = split("/", aws_ecr_repository.app.repository_url)[0]
}

output "gha_push_role_arn" {
  description = "GitHub 저장소 변수 AWS_ROLE_ARN 에 넣는 이미지 푸시 역할(계정 번호가 들어 있으므로 저장소 파일에는 쓰지 않는다)"
  value       = aws_iam_role.gha_push.arn
}

output "gha_deploy_role_arn" {
  description = "GitHub 저장소 변수 AWS_DEPLOY_ROLE_ARN 에 넣는 배포 역할(계정 번호가 들어 있으므로 저장소 파일에는 쓰지 않는다)"
  value       = aws_iam_role.gha_deploy.arn
}

output "db_endpoint" {
  description = "서버 .env의 SPRING_DATASOURCE_URL에 쓰는 RDS 주소"
  value       = aws_db_instance.main.address
}
