# 자동 배포. GitHub Actions 의 배포 job 이 OIDC 로 이 역할을 맡아, 아래 SSM 문서만 서버에서 실행한다.
# 임의의 명령을 보내는 권한은 주지 않는다. 배포 역할은 main 브랜치의 워크플로만 맡을 수 있다(이미지 푸시 역할과 다르게 dev 는 허용하지 않는다).

# 서버에서 실행되는 배포 문서. 커밋 앞 12자리만 받고(형식 검사), 서버의 코드를 그 커밋으로 맞춘 뒤 deploy-ecr.sh 를 실행한다.
resource "aws_ssm_document" "deploy" {
  name            = "${local.prefix}-deploy"
  document_type   = "Command"
  document_format = "JSON"

  content = jsonencode({
    schemaVersion = "2.2"
    description   = "ECR 이미지로 서버를 배포한다. 헬스 체크가 실패하면 이전 태그로 되돌린다."
    parameters = {
      tag = {
        type           = "String"
        description    = "배포할 커밋의 앞 12자리(소문자 16진수)"
        allowedPattern = "^[0-9a-f]{12}$"
      }
    }
    mainSteps = [
      {
        action = "aws:runShellScript"
        name   = "deploy"
        inputs = {
          timeoutSeconds = "900"
          # runShellScript 는 sh(우분투에서는 dash)로 실행되므로 bash 전용 옵션(pipefail)을 쓰지 않는다
          runCommand = [
            "set -eu",
            "cd /home/ubuntu/NBE12-14-final-HOT6",
            "sudo -u ubuntu -H git fetch origin",
            "sudo -u ubuntu -H git checkout --detach {{ tag }}",
            "sudo -u ubuntu -H ./deploy-ecr.sh {{ tag }}",
          ]
        }
      }
    ]
  })

  tags = { Name = "${local.prefix}-deploy" }
}

data "aws_iam_policy_document" "gha_deploy_assume" {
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

    # 서버에 배포하는 일은 main 브랜치의 워크플로만 할 수 있다.
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository}:ref:refs/heads/main"]
    }
  }
}

data "aws_iam_policy_document" "gha_deploy" {
  statement {
    sid       = "SendDeployDocument"
    actions   = ["ssm:SendCommand"]
    resources = [aws_ssm_document.deploy.arn]
  }

  statement {
    sid       = "SendToTeamServer"
    actions   = ["ssm:SendCommand"]
    resources = ["arn:aws:ec2:${var.region}:${data.aws_caller_identity.current.account_id}:instance/*"]

    condition {
      test     = "StringEquals"
      variable = "ssm:resourceTag/Team"
      values   = ["devcos-team06"]
    }
  }

  statement {
    sid       = "ReadCommandResult"
    actions   = ["ssm:ListCommandInvocations", "ssm:GetCommandInvocation", "ssm:DescribeInstanceInformation"]
    resources = ["*"]
  }
}

resource "aws_iam_role" "gha_deploy" {
  name               = "${local.prefix}-gha-deploy-role"
  assume_role_policy = data.aws_iam_policy_document.gha_deploy_assume.json
  tags               = { Name = "${local.prefix}-gha-deploy-role" }
}

resource "aws_iam_role_policy" "gha_deploy" {
  name   = "${local.prefix}-gha-deploy-policy"
  role   = aws_iam_role.gha_deploy.id
  policy = data.aws_iam_policy_document.gha_deploy.json
}
