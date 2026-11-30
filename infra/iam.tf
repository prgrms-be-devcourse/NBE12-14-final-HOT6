# 서버(EC2)가 쓰는 역할. 액세스 키를 서버에 저장하지 않고, 서버가 임시 자격 증명을 받아 쓴다.
# 지금은 SSM(세션 접속) 에이전트 동작에 필요한 권한만 준다. ECR 읽기는 CI/CD를 붙일 때 추가한다.
data "aws_iam_policy_document" "web_assume" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "web" {
  name               = "${local.prefix}-web-role"
  assume_role_policy = data.aws_iam_policy_document.web_assume.json
  tags               = { Name = "${local.prefix}-web-role" }
}

resource "aws_iam_role_policy_attachment" "web_ssm" {
  role       = aws_iam_role.web.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "web" {
  name = "${local.prefix}-web-profile"
  role = aws_iam_role.web.name
  tags = { Name = "${local.prefix}-web-profile" }
}

# 서버에 SSM 세션으로 접속하는 사람이 맡는 운영 역할. 팀 IAM 사용자가 전환해서 쓰고, 세션 이름(GitHub 아이디)이 기록에 남는다.
# 태그 Team=devcos-team06 인 서버에만 접속할 수 있고, 세션을 여는 일 외에는 허용하지 않는다.
data "aws_caller_identity" "current" {}

data "aws_iam_policy_document" "ops_assume" {
  statement {
    actions = ["sts:AssumeRole"]

    principals {
      type        = "AWS"
      identifiers = ["arn:aws:iam::${data.aws_caller_identity.current.account_id}:user/${var.team_iam_user}"]
    }
  }
}

data "aws_iam_policy_document" "ops" {
  statement {
    sid       = "StartSessionOnTeamServer"
    actions   = ["ssm:StartSession"]
    resources = ["arn:aws:ec2:${var.region}:${data.aws_caller_identity.current.account_id}:instance/*"]

    condition {
      test     = "StringEquals"
      variable = "ssm:resourceTag/Team"
      values   = ["devcos-team06"]
    }
  }

  statement {
    sid       = "StartSessionShellDocument"
    actions   = ["ssm:StartSession"]
    resources = ["arn:aws:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:document/SSM-SessionManagerRunShell"]
  }

  statement {
    sid       = "ManageOwnSessions"
    actions   = ["ssm:TerminateSession", "ssm:ResumeSession"]
    resources = ["arn:aws:ssm:*:*:session/$${aws:userid}-*"]
  }

  statement {
    sid       = "ReadOnlyLookup"
    actions   = ["ssm:DescribeSessions", "ssm:GetConnectionStatus", "ssm:DescribeInstanceInformation", "ssm:DescribeInstanceProperties", "ec2:DescribeInstances"]
    resources = ["*"]
  }
}

resource "aws_iam_role" "ops" {
  name               = "${local.prefix}-ops-role"
  assume_role_policy = data.aws_iam_policy_document.ops_assume.json
  tags               = { Name = "${local.prefix}-ops-role" }
}

resource "aws_iam_role_policy" "ops" {
  name   = "${local.prefix}-ops-policy"
  role   = aws_iam_role.ops.id
  policy = data.aws_iam_policy_document.ops.json
}
