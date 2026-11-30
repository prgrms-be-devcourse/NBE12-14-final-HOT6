variable "region" {
  description = "AWS 리전 (서울만 사용)"
  type        = string
  default     = "ap-northeast-2"
}

variable "aws_profile" {
  description = "aws configure로 만든 프로필 이름"
  type        = string
  default     = "devcos-team06"
}

variable "db_password" {
  description = "RDS 마스터 비밀번호. TF_VAR_db_password 환경 변수로 전달한다."
  type        = string
  sensitive   = true
}

variable "key_pair_name" {
  description = "콘솔에서 미리 만든 키 페어 이름"
  type        = string
  default     = "devcos-team06-key"
}

variable "eip_name_tag" {
  description = "콘솔에서 미리 할당한 탄력적 IP의 Name 태그 값"
  type        = string
  default     = "devcos-team06-eip"
}

variable "ec2_instance_type" {
  type    = string
  default = "t3.medium"
}

variable "db_instance_class" {
  description = "부족하면 db.t4g.small로 올린다."
  type        = string
  default     = "db.t4g.micro"
}

variable "github_repository" {
  description = "이미지 푸시 역할을 맡을 수 있는 GitHub 저장소(소유자/이름)"
  type        = string
  default     = "prgrms-be-devcourse/NBE12-14-final-HOT6"
}

variable "github_owner_id" {
  description = "GitHub 조직(소유자)의 고유 번호. 조직이 OIDC 토큰의 sub 에 owner@번호, 저장소@번호 형식을 쓰도록 설정해 두었다(비밀 값이 아니다)."
  type        = string
  default     = "88020948"
}

variable "github_repository_id" {
  description = "GitHub 저장소의 고유 번호. sub 의 저장소@번호 부분이다(비밀 값이 아니다)."
  type        = string
  default     = "1456305426"
}

variable "github_deploy_environment" {
  description = "서버 배포 job 이 쓰는 GitHub 환경 이름. 이 환경에 승인자와 배포 가능 브랜치(main)를 설정해 두고, 배포 역할은 이 환경의 job 만 맡을 수 있다."
  type        = string
  default     = "production"
}

variable "image_push_branches" {
  description = "ECR 이미지 푸시 역할을 맡을 수 있는 브랜치. 이미지 빌드 시험이 끝나 main 만 허용한다."
  type        = list(string)
  default     = ["main"]
}

variable "team_iam_user" {
  description = "운영 역할로 전환할 수 있는 팀 IAM 사용자 이름"
  type        = string
  default     = "devcos-team06"
}
