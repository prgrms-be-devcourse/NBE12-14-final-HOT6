output "server_ip" {
  description = "서버의 탄력적 IP"
  value       = data.aws_eip.main.public_ip
}

output "ssm_command" {
  description = "서버 접속(SSH 22번은 닫혀 있다). 운영 역할 프로필로 SSM 세션을 연다"
  value       = "aws ssm start-session --target ${aws_instance.web.id} --profile devcos-ops"
}

output "db_endpoint" {
  description = "서버 .env의 SPRING_DATASOURCE_URL에 쓰는 RDS 주소"
  value       = aws_db_instance.main.address
}
