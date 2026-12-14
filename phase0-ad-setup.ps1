# Phase 0: Prepare AD test objects for the Keycloak realm 'jaisy'
# Run on the domain controller (WIN-N1DE007DP7R.lab.local) in PowerShell "Run as Administrator".
# Creates the test OU with its users and groups, plus the bind account svc-keycloak in CN=Users.
# The bind account is kept outside the test OU so Keycloak doesn't import it as a user.

Import-Module ActiveDirectory

$base = "DC=lab,DC=local"
$ou   = "OU=KeycloakTest,$base"

# 1. Test OU
if (-not (Get-ADOrganizationalUnit -Filter "DistinguishedName -eq '$ou'" -ErrorAction SilentlyContinue)) {
    New-ADOrganizationalUnit -Name "KeycloakTest" -Path $base
}

# Passwords must meet the domain password policy (length + complexity)
$svcPw  = Read-Host -AsSecureString "Password for svc-keycloak (service account)"
$userPw = Read-Host -AsSecureString "Password for test users kc.user1 / kc.user2 / kc.disabled"

# 2. Service account (read-only bind account, normal Domain User), outside the test OU
New-ADUser -Name "svc-keycloak" -SamAccountName "svc-keycloak" -UserPrincipalName "svc-keycloak@lab.local" `
    -Path "CN=Users,$base" -AccountPassword $svcPw -Enabled $true -PasswordNeverExpires $true `
    -Description "Keycloak LDAP bind account (realm jaisy test)"

# 3. Test users (kc.disabled is created disabled)
foreach ($u in "kc.user1", "kc.user2", "kc.disabled") {
    New-ADUser -Name $u -SamAccountName $u -UserPrincipalName "$u@lab.local" `
        -GivenName $u -Surname "Test" -DisplayName "$u Test" -EmailAddress "$u@lab.local" `
        -Path $ou -AccountPassword $userPw -Enabled ($u -ne "kc.disabled")
}

# 4. Test groups + memberships
New-ADGroup -Name "KC-Admins" -GroupScope Global -GroupCategory Security -Path $ou
New-ADGroup -Name "KC-Users"  -GroupScope Global -GroupCategory Security -Path $ou
Add-ADGroupMember -Identity "KC-Admins" -Members "kc.user1"
Add-ADGroupMember -Identity "KC-Users"  -Members "kc.user1", "kc.user2"

# 5. Verify
Write-Host "`n--- Objects in $ou ---"
Get-ADObject -SearchBase $ou -Filter * | Sort-Object ObjectClass, Name | Format-Table Name, ObjectClass -AutoSize
Write-Host "--- Users ---"
Get-ADUser -SearchBase $ou -Filter * -Properties mail, memberOf |
    Format-Table SamAccountName, Enabled, mail, @{n="Groups"; e={($_.memberOf | ForEach-Object { ($_ -split ",")[0] -replace "CN=" }) -join ", "}} -AutoSize
