# 이미지 저장소. 저장소 1개에 태그(backend-<커밋>, frontend-<커밋>)로 백엔드와 프론트 이미지를 나눈다.
# ECR 저장소 이름은 하이픈을 연달아 쓸 수 없어서, 다른 자원의 이름 규칙(하이픈 두 개)과 달리 하이픈 하나로 쓴다.
resource "aws_ecr_repository" "app" {
  name                 = "devcos-team06-app"
  image_tag_mutability = "IMMUTABLE" # 커밋마다 태그가 유일하므로 덮어쓰지 못하게 한다

  image_scanning_configuration {
    scan_on_push = true
  }

  tags = { Name = "devcos-team06-app" }
}

# 오래된 이미지를 지워 저장 비용을 줄인다. 백엔드와 프론트를 각각 최근 10개씩 남기고, 태그가 없는 이미지는 하루 뒤 지운다.
resource "aws_ecr_lifecycle_policy" "app" {
  repository = aws_ecr_repository.app.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "태그 없는 이미지는 하루 뒤 삭제"
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 1
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "백엔드 이미지는 최근 10개만 보관"
        selection = {
          tagStatus     = "tagged"
          tagPrefixList = ["backend-"]
          countType     = "imageCountMoreThan"
          countNumber   = 10
        }
        action = { type = "expire" }
      },
      {
        rulePriority = 3
        description  = "프론트 이미지는 최근 10개만 보관"
        selection = {
          tagStatus     = "tagged"
          tagPrefixList = ["frontend-"]
          countType     = "imageCountMoreThan"
          countNumber   = 10
        }
        action = { type = "expire" }
      },
    ]
  })
}

# 서버(인스턴스 프로파일)가 이 저장소의 이미지를 받아 가는 권한. 쓰기는 허용하지 않는다.
data "aws_iam_policy_document" "web_ecr_pull" {
  statement {
    sid       = "EcrLogin"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid       = "EcrPullApp"
    actions   = ["ecr:BatchCheckLayerAvailability", "ecr:GetDownloadUrlForLayer", "ecr:BatchGetImage"]
    resources = [aws_ecr_repository.app.arn]
  }
}

resource "aws_iam_role_policy" "web_ecr_pull" {
  name   = "${local.prefix}-web-ecr-pull"
  role   = aws_iam_role.web.id
  policy = data.aws_iam_policy_document.web_ecr_pull.json
}

# GitHub Actions 가 저장된 키 없이 이 역할을 맡아 이미지를 올린다(OIDC). 공급자는 계정 공용으로 이미 있어서 만들지 않고 참조만 한다.
data "aws_iam_openid_connect_provider" "github" {
  url = "https://token.actions.githubusercontent.com"
}

# 이 조직의 토큰 sub 는 기본 형식(repo:소유자/저장소:...)이 아니라 고유 번호가 붙은 repo:소유자@번호/저장소@번호:ref:... 형식이다.
# 저장소 이름이 바뀌거나 같은 이름으로 다시 만들어져도 같은 역할을 맡지 못한다. 이미지 푸시와 배포 역할의 신뢰 조건이 함께 쓴다.
locals {
  github_sub_prefix = "repo:${split("/", var.github_repository)[0]}@${var.github_owner_id}/${split("/", var.github_repository)[1]}@${var.github_repository_id}"
}

data "aws_iam_policy_document" "gha_push_assume" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = [data.aws_iam_openid_connect_provider.github.arn]
    }

    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }

    # image_push_branches 에 적은 브랜치의 워크플로만 맡을 수 있다. 다른 브랜치와 풀 리퀘스트는 거부된다.
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = [for branch in var.image_push_branches : "${local.github_sub_prefix}:ref:refs/heads/${branch}"]
    }
  }
}

data "aws_iam_policy_document" "gha_push" {
  statement {
    sid       = "EcrLogin"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "EcrPushApp"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:InitiateLayerUpload",
      "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload",
      "ecr:PutImage",
      "ecr:DescribeImages",
      # docker push 가 올리기 전후로 매니페스트를 조회(HEAD)하는데, ECR 에서는 이 조회가 읽기 권한으로 취급된다
      "ecr:BatchGetImage",
    ]
    resources = [aws_ecr_repository.app.arn]
  }
}

resource "aws_iam_role" "gha_push" {
  name               = "${local.prefix}-gha-push-role"
  assume_role_policy = data.aws_iam_policy_document.gha_push_assume.json
  tags               = { Name = "${local.prefix}-gha-push-role" }
}

resource "aws_iam_role_policy" "gha_push" {
  name   = "${local.prefix}-gha-push-policy"
  role   = aws_iam_role.gha_push.id
  policy = data.aws_iam_policy_document.gha_push.json
}
