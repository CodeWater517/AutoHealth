"""Small Chinese numbers in explicit unit phrases, up to ninety-nine."""

DIGITS = "零一二三四五六七八九"


def chinese_digits(match):
    token = match[0].replace("两", "二")
    if len(token) == 1 and token in DIGITS:
        return str(DIGITS.index(token))
    if token.count("十") == 1:
        tens, ones = token.split("十")
        if len(tens) <= 1 and len(ones) <= 1:
            return str((DIGITS.index(tens) if tens else 1) * 10 + DIGITS.index(ones))
    return token
