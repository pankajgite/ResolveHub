export function validate(form) {
  const errors = {}
  const data = Object.fromEntries(new FormData(form))
  const { confirmPassword, ...values } = data
  for (const key of Object.keys(values)) {
    if (key !== 'password') values[key] = values[key].trim()
    if (!values[key].trim()) errors[key] = 'This field is required.'
  }
  values.organizationSlug = values.organizationSlug.toLowerCase()
  values.adminEmail = values.adminEmail.toLowerCase()
  for (const key of ['organizationName', 'adminName']) {
    if (values[key].length > 150) errors[key] = 'Use at most 150 characters.'
  }
  if (values.organizationSlug.length > 100 || !/^[a-z0-9]+(-[a-z0-9]+)*$/.test(values.organizationSlug)) {
    errors.organizationSlug = 'Use letters, numbers and single hyphens, up to 100 characters.'
  }
  for (const key of ['adminEmail', 'contactEmail']) {
    if (values[key].length > 320 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(values[key])) {
      errors[key] = 'Enter a valid email address.'
    }
  }
  const password = values.password
  if (password.length < 12 || !password.trim() || password.includes('\0') ||
      new TextEncoder().encode(password).length > 72) {
    errors.password = 'Use at least 12 characters and at most 72 UTF-8 bytes.'
  }
  if (!confirmPassword || password !== confirmPassword) errors.confirmPassword = 'Passwords must match.'
  return { errors, values }
}
