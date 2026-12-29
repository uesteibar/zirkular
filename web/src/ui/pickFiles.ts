/** Opens the system file picker and resolves to what was chosen (nothing, when it was dismissed). `accept`: the types it offers. */
export function pickFiles(accept = ''): Promise<File[]> {
  return new Promise((resolve) => {
    const input = document.createElement('input')
    input.type = 'file'
    input.multiple = true
    input.accept = accept
    input.hidden = true
    const done = (files: File[]) => {
      input.remove()
      resolve(files)
    }
    input.addEventListener('change', () => done([...(input.files ?? [])]))
    input.addEventListener('cancel', () => done([]))
    // Some phones only open the picker from an input that is in the page.
    document.body.append(input)
    input.click()
  })
}
